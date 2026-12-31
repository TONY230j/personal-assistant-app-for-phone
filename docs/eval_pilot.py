"""Tests single navigation steps. Usage: eval_pilot.py model.litertlm pilot|pilot2"""
import json,sys,os,re,time,litert_lm as L
L.set_min_log_severity(L.LogSeverity.ERROR)
R=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))+'/app/src/'
P=open(R+'main/assets/pilot.txt').read(); S=json.load(open(R+'test/resources/'+sys.argv[2]+'.json')); good=0; raws=[]; t=time.time()
with L.Engine(sys.argv[1],backend=L.Backend.CPU(),max_num_tokens=2048,cache_dir=os.path.dirname(os.path.abspath(sys.argv[1]))) as e:
  for s in S:
    with e.create_conversation(system_message=P,sampler_config=L.SamplerConfig(top_k=1,temperature=0.0),max_output_tokens=40) as c:
      r=c.send_message(f"GOAL: {s['goal']}\nDONE: {'; '.join(s['done'])}\nSCREEN:\n{s['screen']}")
    x=''.join(i.text for i in r.contents.contents if hasattr(i,'text')) if not isinstance(r,dict) and hasattr(r.contents,'contents') else ''.join(i.get('text','') for i in r['content'])
    raws.append(x)
    d={k.strip():v.strip() for k,v in (l.split(':',1) for l in x.splitlines() if ':' in l)}
    act=d.get('ACTION','?'); x='FINISH' if d.get('REACHED')=='YES' or act=='STOP' else {'TAP':'TAP '+d.get('NUMBER','?'),'TYPE':'TYPE '+d.get('NUMBER','?')+' '+d.get('TEXT','?')}.get(act,act)
    ok=bool(re.match(s['ok'],x)); good+=ok
    print(s['id'],'OK ' if ok else 'BAD',s['goal'],'|',x,flush=True)
print(good,'of',len(S),round(time.time()-t),'s')
json.dump(raws,open(R+'test/resources/'+sys.argv[2]+'_answers.json','w'),indent=1)
