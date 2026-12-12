"""Run after building the standard host-test engine. Uses only local HTTP."""
import tempfile, os, subprocess, re, requests
with tempfile.TemporaryDirectory() as d:
 f=d+'/site.conf'
 for i in range(2):
  p=subprocess.Popen(['app/build/test-engine-standard','--config',f,'rcd','--rc-addr','127.0.0.1:0','--log-level','INFO'],env=dict(os.environ,VIBE_CONFIG_KEY='test-key',RCLONE_RC_USER='test',RCLONE_RC_PASS='test'),stderr=subprocess.PIPE)
  try:
   for line in p.stderr:
    m=re.search(r'http://127.0.0.1:\d+',line.decode())
    if m: break
   def call(method,**kw):
    r=requests.post(m[0]+'/'+method,json=kw,auth=('test','test'),timeout=5).json()
    assert 'error' not in r,r
    return r
   if i:
    print(call('config/get',name='site').keys())
    break
   for b in call('config/providers')['providers']:
    if b['Name']=='drive':print(b.keys())
   for field in [{},dict(client_id='x'),dict(client_secret='y'),dict(client_id=' ',client_secret='z')]:
    result=requests.post(m[0]+'/config/create',auth=('test','test'),json=dict(name='site',type='drive',parameters=field,opt=dict(nonInteractive=True)),timeout=3).json()
    assert 'Client ID' in result['error'],result
   print('missing credentials rejected')
   opt=dict(all=True,nonInteractive=True)
   for _ in range(20):
    r=call('config/create',name='site',type='drive',parameters={},opt=opt)
    o=r['Option']
    if not o:break
    k=o['Name']
    print(k,o.get('DefaultStr'),o.get('IsPassword'),o.get('Type'))
    if k=='config_is_local':
     opt.update({'continue':True,'state':r['State'],'result':'true'})
     call('config/create',name='site',type='drive',parameters={},opt=opt,_async=True)
     redirected=False
     for _ in range(10):
      import time
      time.sleep(.1)
      if not p.stderr.peek(1):break
      line=p.stderr.readline().decode()
      if line.startswith('VIBE_AUTH '):
       url=line.split()[1]
       assert url.startswith('http://127.0.0.1:'),url
       redirect=requests.get(url,allow_redirects=False,timeout=3).headers['Location']
       assert 'client_id=test-id' in redirect
       print('redirect uses test-id')
       redirected=True
       break
     assert redirected
     break
    opt.update({'continue':True,'state':r['State'],'result':dict(client_id='test-id',client_secret='test-secret').get(k,o['DefaultStr'])})
   print(open(f).read(40))
  finally:
   p.kill()
   p.wait()
