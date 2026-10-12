"""把 权限方案.html 转为 LibreOffice 友好的 HTML，再生成 docx：python3 build.py <src.html> <out.docx>"""
import re, subprocess, sys, os, tempfile, shutil, zipfile
src, out = sys.argv[1], sys.argv[2]
s = open(src, encoding='utf-8').read()
def box(m):
    color = {'note': '#EEF3F9', 'flow': '#EEF3F9'}[m.group(1)]
    return f'<table width="100%" border="1" cellspacing="0" cellpadding="6" bordercolor="#0B3A6E"><tr><td bgcolor="{color}">{m.group(2)}</td></tr></table>'
s = re.sub(r'<div class="(note|flow)">(.*?)</div>', box, s, flags=re.S)
s = s.replace('<table class="cover-meta" style="width:60%; margin-left:20%;">', '<table width="70%" align="center" border="0" cellpadding="3">')
s = s.replace('<table>', '<table width="100%" border="1" cellspacing="0" cellpadding="4" bordercolor="#8C959F">')
s = re.sub(r'<th( style="width:(\d+)%;")?', lambda m: '<th bgcolor="#DBE7F5" align="left"' + (f' width="{m.group(2)}%"' if m.group(2) else ''), s)
s = re.sub(r'<td style="width:(\d+)%;">', r'<td width="\1%">', s)
s = s.replace('<h1>', '<h1 align="center"><font color="#0B3A6E">').replace('</h1>', '</font></h1>')
tmp = tempfile.mkdtemp()
name = os.path.splitext(os.path.basename(out))[0]
open(os.path.join(tmp, name + '.html'), 'w', encoding='utf-8').write(s)
subprocess.run(['soffice', '--headless', '--infilter=HTML (StarWriter)', '--convert-to', 'docx:MS Word 2007 XML',
                os.path.join(tmp, name + '.html'), '--outdir', tmp], check=True, capture_output=True)
font = '<w:rFonts w:ascii="Microsoft YaHei" w:hAnsi="Microsoft YaHei" w:eastAsia="Microsoft YaHei" w:cs="Microsoft YaHei"/>'
with zipfile.ZipFile(os.path.join(tmp, name + '.docx')) as zin, zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        data = zin.read(item.filename)
        if item.filename in ('word/styles.xml', 'word/document.xml'):
            data = re.sub(r'<w:rFonts[^>]*/>', font, data.decode('utf-8')).encode('utf-8')
        zout.writestr(item, data)
shutil.rmtree(tmp)
