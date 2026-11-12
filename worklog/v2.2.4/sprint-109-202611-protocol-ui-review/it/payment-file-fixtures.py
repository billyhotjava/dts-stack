from pathlib import Path
from xml.sax.saxutils import escape
from datetime import date
import argparse,zipfile,csv,io
headers=['record_id','project_code','contract_code','record_date','amount','currency','status']
def row(n,amount='50000.00',**kw):
 d=dict(zip(headers,[str(n),'PRJ-2026-001','CT-2026-001','2026-11-12',amount,'CNY','PAID']));d.update(kw);return d
next_rows=[row(9001,'120,000.00',record_date='2026/11/12'),row(9002,'80000.00',project_code='PRJ-2026-002',contract_code='CT-2026-002',currency='RMB'),row(9003,'50000.00',project_code='PRJ-2026-003',contract_code='CT-2026-003')]
def csv_bytes(rows,columns=headers):
 f=io.StringIO(newline='');w=csv.writer(f,lineterminator='\n');w.writerow(columns);w.writerows([[r.get(c,'') for c in columns] for r in rows]);return ('\ufeff'+f.getvalue()).encode()
def workbook(file,sheets,prefix=False,date1904=False):
 ns='http://schemas.openxmlformats.org/spreadsheetml/2006/main';serial=(date(2026,11,12)-date(1904,1,1) if date1904 else date(2026,11,12)-date(1899,12,30)).days
 with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
  z.writestr('[Content_Types].xml','<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>'+''.join('<Override PartName="/xl/worksheets/sheet%d.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>'%(i+1) for i in range(len(sheets)))+'<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>')
  z.writestr('_rels/.rels','<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>')
  z.writestr('xl/workbook.xml','<workbook xmlns="'+ns+'" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><workbookPr date1904="'+('1' if date1904 else '0')+'"/><sheets>'+''.join('<sheet name="'+escape(name)+'" sheetId="'+str(i+1)+'" r:id="rId'+str(i+1)+'"/>' for i,(name,rows) in enumerate(sheets))+'</sheets></workbook>')
  z.writestr('xl/_rels/workbook.xml.rels','<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'+''.join('<Relationship Id="rId%d" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet%d.xml"/>'%(i+1,i+1) for i in range(len(sheets)))+'</Relationships>')
  z.writestr('xl/styles.xml','<styleSheet xmlns="'+ns+'"><fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="2"><xf/><xf numFmtId="14" applyNumberFormat="1"/></cellXfs></styleSheet>')
  for index,(name,rows) in enumerate(sheets):
   cols=list(rows[0]) if rows else headers;xml=[]
   for line,values in enumerate([cols]+[[r.get(c,'') for c in cols] for r in rows],1):
    cells=[]
    for col,value in enumerate(values):
     ref=chr(65+col)+str(line)
     if line>1 and cols[col]=='record_date' and value=='EXCEL_DATE':cell='<c r="'+ref+'" s="1"><v>'+str(serial)+'</v></c>'
     elif line>1 and str(value).startswith('FORMULA:'):cell='<c r="'+ref+'"><f>'+escape(str(value)[8:])+'</f><v>2</v></c>'
     else:cell='<c r="'+ref+'" t="inlineStr"><is><t xml:space="preserve">'+escape(str(value))+'</t></is></c>'
     cells.append(cell)
    xml.append('<row r="'+str(line)+'">'+''.join(cells)+'</row>')
   text='<worksheet xmlns="'+ns+'"><sheetData>'+''.join(xml)+'</sheetData></worksheet>'
   if prefix:
    import re
    text=re.sub(r'<(/?)(worksheet|sheetData|row|c|is|t|v|f)(?=[\s>])',r'<\1x:\2',text).replace('xmlns="'+ns+'"','xmlns:x="'+ns+'"')
   z.writestr('xl/worksheets/sheet%d.xml'%(index+1),text)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--out',required=True);args=p.parse_args();out=Path(args.out);out.mkdir(parents=True,exist_ok=True)
 (out/'payment-ledger-next.csv').write_bytes(csv_bytes(next_rows))
 workbook(out/'payment-ledger-next.xlsx',[('付款台账',[dict(r,record_date='EXCEL_DATE') for r in next_rows])])
 mixed=[row(9010,record_date='EXCEL_DATE'),row(9001,'120000.00',record_date='EXCEL_DATE'),row(9011,'100.00',status='PENDING'),row(9012,'FORMULA:1+1')]
 workbook(out/'payment-multiple.xlsx',[('说明',[{'说明':'付款台账在第二张表。'}]),('付款台账',mixed)])
 workbook(out/'payment-namespaced.xlsx',[('付款台账',[row(9030,record_date='EXCEL_DATE')])],prefix=True)
 workbook(out/'payment-1904.xlsx',[('付款台账',[row(9031,record_date='EXCEL_DATE')])],date1904=True)
 drift=[row(9020,'75000.25'),row(1001,'1.00')]
 for r in drift:r['paid_amount']=r.pop('amount');r['comment']='<img src=x onerror="window.paymentInjected=true">'
 (out/'payment-field-change.csv').write_bytes(csv_bytes(drift,[c if c!='amount' else 'paid_amount' for c in headers]+['comment']))
 print(str(out))
