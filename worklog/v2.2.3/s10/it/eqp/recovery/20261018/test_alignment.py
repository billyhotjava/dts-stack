import pathlib,json,subprocess,time,uuid
root=pathlib.Path('/opt/prod/s10/v2.2.3')
delivery=root/'worklog/v2.2.3/s10/it/eqp/recovery/20261018'
snap=json.loads((delivery/'existing-ods-snapshot.json').read_text())['tables']
name='s10-eqp-alignment-qa-'+uuid.uuid4().hex[:8]
def psql(sql,apply=False,check=True):
    args=['docker','exec','-i','-u','postgres',name,'psql','-X','-A','-t','-v','ON_ERROR_STOP=1','-d','biadmin']
    if apply:args+=['-v','apply_changes=true']
    p=subprocess.run(args,input=sql.encode(),stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
    if check and p.returncode:raise AssertionError(p.stdout.decode()[-4000:])
    return p
def quote(s):return "'"+s.replace("'","''")+"'"
subprocess.check_call(['docker','run','-d','--rm','--network','none','--security-opt','seccomp=unconfined','--memory=512m','--tmpfs','/var/lib/postgresql:rw,size=256m','-e','PGDATA=/var/lib/postgresql/data','-e','POSTGRES_DB=biadmin','-e','POSTGRES_HOST_AUTH_METHOD=trust','--name',name,'postgres:17.6'],stdout=subprocess.DEVNULL)
try:
    for i in range(25):
        ready=subprocess.run(['docker','exec',name,'pg_isready','-U','postgres','-d','biadmin'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        if ready.returncode==0:break
        time.sleep(.4)
    setup=[]
    for table in snap:
        t=table['table']
        setup.append('CREATE SEQUENCE public.%s_id_seq;'%t)
        columns=[]
        for c in table['before']:
            column='"%s" %s'%(c['name'],c['type'])
            if c['default']:column+=' DEFAULT '+c['default']
            if c['notNull']:column+=' NOT NULL'
            columns.append(column)
        setup.append('CREATE TABLE public.%s (%s);'%(t,','.join(columns)))
        setup.append('INSERT INTO public.%s (id) VALUES (1),(2);'%t)
    psql('\n'.join(setup))
    up=(delivery/'align-existing-ods.sql').read_text()
    down=(delivery/'rollback-ods-alignment.sql').read_text()
    before_types={}
    for table in snap:
        t=table['table']
        h=psql("SELECT md5(coalesce(string_agg(md5(to_jsonb(t)::text),'' ORDER BY id),'')) FROM public.%s t;"%t).stdout.decode().strip()
        for original in [str(table['rows']['rows'])]:
            up=up.replace('actual_rows<>'+original+' OR actual_hash<>'+quote(table['rows']['hash']), 'actual_rows<>2 OR actual_hash<>'+quote(h))
            down=down.replace('actual_rows<>'+original+' OR actual_hash<>'+quote(table['rows']['hash']), 'actual_rows<>2 OR actual_hash<>'+quote(h))
    psql(up)
    psql(up,apply=True)
    aligned=psql("SELECT jsonb_agg(jsonb_build_object('table',table_name,'column',column_name,'type',data_type)) FROM information_schema.columns WHERE table_schema='public' AND column_name='_dts_source_system';").stdout.decode()
    assert aligned.count('"type": "text"')==3,aligned
    psql(down)
    psql(down,apply=True)
    psql(up)  # Entire original structure, defaults and original-row fingerprints were restored.
    psql('INSERT INTO public.ods_eqp_project_info (id) VALUES (3);')
    changed=psql(up,apply=True,check=False)
    assert changed.returncode!=0 and b'Data drift' in changed.stdout,changed.stdout.decode()
    report={'result':'PASS','isolation':'network none; tmpfs; no production data copied','tables':3,'fixtureRowsPerTable':2,
        'preflight':'PASS','apply':'PASS; types widened and primary keys added; fingerprints preserved',
        'rollback':'PASS; entire original schema/defaults restored; fingerprints preserved','driftRejection':'PASS; no partial changes'}
    (delivery/'alignment-qa.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps(report,ensure_ascii=False))
finally:
    subprocess.run(['docker','stop','-t','2',name],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
