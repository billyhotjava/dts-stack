import importlib.util
from pathlib import Path
import unittest
import uuid

spec = importlib.util.spec_from_file_location("repair", Path(__file__).resolve().parents[1] / "tools/catalog-ownership-repair.py")
repair = importlib.util.module_from_spec(spec)
spec.loader.exec_module(repair)
ORGS = [{"id":"1152","name":"信息化","dept_code":None},{"id":"1153","name":"财务部","dept_code":None}]
USERS = {"gaoxin":{"username":"gaoxin","dept_code":"1152"},"xiezm":{"username":"xiezm","dept_code":"1153"}}

class OwnershipRepairTest(unittest.TestCase):
    def row(self, **values):
        return dict({"table":"catalog_dataset","id":str(uuid.uuid4()),"owner":"gaoxin","department":"信息化","revision":"123","approved":True,"new_owner":"gaoxin","new_department":"1152"}, **values)
    def test_unique_names_are_normalized(self):
        self.assertEqual(repair.canonical_department(ORGS,"信息化"),"1152")
        self.assertEqual(repair.proposal(self.row(),ORGS,USERS)["status"],"REVIEW")
    def test_duplicate_names_require_confirmation(self):
        with self.assertRaises(ValueError): repair.canonical_department(ORGS+[dict(ORGS[0],id="999")],"信息化")
    def test_service_owners_never_receive_a_guessed_person(self):
        row=repair.proposal(self.row(owner="service:dts-platform-quality"),ORGS,USERS)
        self.assertEqual(row["status"],"MANUAL_CONFIRMATION")
        self.assertFalse(row["approved"])
    def test_mismatches_are_rejected_before_any_write(self):
        with self.assertRaises(ValueError): repair.validated_plan({"rows":[self.row(new_department="1153")]},ORGS,USERS,"xiezm")
    def test_approval_must_be_an_actual_boolean(self):
        self.assertEqual(repair.validated_plan({"rows":[self.row(approved="false")]},ORGS,USERS,"xiezm"),[])
    def test_duplicate_asset_rows_are_rejected(self):
        row=self.row()
        with self.assertRaises(ValueError): repair.validated_plan({"rows":[row,row]},ORGS,USERS,"xiezm")
    def test_updates_and_rollbacks_are_conditional_on_original_revision_and_values(self):
        row=self.row(applied_revision="124")
        sql=repair.update_sql(row,"xiezm")
        self.assertIn("xmin::text='123'",sql)
        self.assertIn("owner IS NOT DISTINCT FROM 'gaoxin'",sql)
        self.assertIn("version = version + 1",sql)
        self.assertIn("xmin::text='124'",repair.update_sql(row,"xiezm",True))
    def test_extension_repairs_preserve_the_effective_inherited_owner(self):
        row=repair.proposal(self.row(table="catalog_asset_extension",owner=None,department=None,effective_owner="gaoxin",effective_department="信息化",ownership_overridden=False),ORGS,USERS)
        self.assertEqual(row["new_owner"],"gaoxin")
        self.assertEqual(row["new_department"],"1152")
        self.assertIn("ownership_overridden=true",repair.update_sql(row,"xiezm"))
        self.assertIn("ownership_overridden='False'::boolean",repair.update_sql(dict(row,applied_revision="124"),"xiezm",True))
    def test_identifiers_and_table_names_are_validated(self):
        with self.assertRaises(ValueError): repair.update_sql(self.row(table="arbitrary_table"),"xiezm")
        with self.assertRaises(ValueError): repair.update_sql(self.row(id="invalid uuid"),"xiezm")

if __name__ == "__main__": unittest.main()
