package com.yuzhi.dts.mdm.web;

import com.yuzhi.dts.mdm.domain.MdmOrganization;
import com.yuzhi.dts.mdm.domain.MdmPerson;
import com.yuzhi.dts.mdm.service.MdmInstitutionalSyncService;
import com.yuzhi.dts.mdm.service.MdmOrganizationService;
import com.yuzhi.dts.mdm.service.MdmPersonService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Internal maintenance and institutional MDM ingest APIs ({@code /api/internal/mdm/v1/*}). */
@RestController
@RequestMapping("/api/internal/mdm/v1")
public class MdmMaintenanceResource {

    private final MdmOrganizationService organizationService;
    private final MdmPersonService personService;
    private final MdmInstitutionalSyncService institutionalSyncService;

    public MdmMaintenanceResource(
        MdmOrganizationService organizationService,
        MdmPersonService personService,
        MdmInstitutionalSyncService institutionalSyncService
    ) {
        this.organizationService = organizationService;
        this.personService = personService;
        this.institutionalSyncService = institutionalSyncService;
    }

    @GetMapping("/orgs")
    public ResponseEntity<ApiEnvelope<List<MdmOrganization>>> listOrgs(
        @RequestParam(name = "enabled", required = false) Boolean enabled,
        @RequestParam(name = "parentDeptCode", required = false) String parentDeptCode,
        @RequestParam(name = "keyword", required = false) String keyword
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(organizationService.list(enabled, parentDeptCode, keyword)));
    }

    @GetMapping("/orgs/{deptCode}")
    public ResponseEntity<ApiEnvelope<MdmOrganization>> getOrg(@PathVariable("deptCode") String deptCode) {
        return ResponseEntity.ok(ApiEnvelope.ok(organizationService.getByDeptCode(deptCode)));
    }

    @PostMapping("/orgs")
    public ResponseEntity<ApiEnvelope<MdmOrganization>> createOrg(@RequestBody MdmOrganizationService.CreateOrgRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiEnvelope.ok(organizationService.create(request)));
    }

    @PutMapping("/orgs/{deptCode}")
    public ResponseEntity<ApiEnvelope<MdmOrganization>> updateOrg(
        @PathVariable("deptCode") String deptCode,
        @RequestBody MdmOrganizationService.UpdateOrgRequest request
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(organizationService.update(deptCode, request)));
    }

    @GetMapping("/persons")
    public ResponseEntity<ApiEnvelope<List<MdmPerson>>> listPersons(
        @RequestParam(name = "deptCode", required = false) String deptCode,
        @RequestParam(name = "status", required = false) Integer status,
        @RequestParam(name = "account", required = false) String account,
        @RequestParam(name = "keyword", required = false) String keyword
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(personService.list(deptCode, status, account, keyword)));
    }

    @GetMapping("/persons/{personCode}")
    public ResponseEntity<ApiEnvelope<MdmPerson>> getPerson(@PathVariable("personCode") String personCode) {
        return ResponseEntity.ok(ApiEnvelope.ok(personService.getByPersonCode(personCode)));
    }

    @PostMapping("/persons")
    public ResponseEntity<ApiEnvelope<MdmPerson>> createPerson(@RequestBody MdmPersonService.CreatePersonRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiEnvelope.ok(personService.create(request)));
    }

    @PutMapping("/persons/department")
    public ResponseEntity<ApiEnvelope<MdmPerson>> updatePersonDepartment(
        @RequestBody MdmPersonService.UpdatePersonDepartmentRequest request
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(personService.updateDepartment(request)));
    }

    @PutMapping("/persons/{personCode}")
    public ResponseEntity<ApiEnvelope<MdmPerson>> updatePerson(
        @PathVariable("personCode") String personCode,
        @RequestBody MdmPersonService.UpdatePersonRequest request
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(personService.update(personCode, request)));
    }

    @PostMapping("/mdm-sync")
    public ResponseEntity<ApiEnvelope<MdmInstitutionalSyncService.MdmSyncReport>> mdmSync(
        @RequestBody MdmInstitutionalSyncService.MdmSyncRequest request
    ) {
        return ResponseEntity.ok(ApiEnvelope.ok(institutionalSyncService.syncBatch(request)));
    }
}
