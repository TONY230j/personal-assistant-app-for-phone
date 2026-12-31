"""Runs the on-phone model over samples.json. Usage: eval_model.py model.litertlm samples|unseen"""
import json,sys,time,os,litert_lm as L
L.set_min_log_severity(L.LogSeverity.ERROR)
root=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P=open(root+'/app/src/main/assets/'+('chat.txt' if sys.argv[2].startswith('chats') else 'prompt.txt')).read()
S=json.load(open(root+'/app/src/test/resources/'+sys.argv[2]+'.json'))
e=L.Engine(sys.argv[1],backend=L.Backend.CPU(),max_num_tokens=2048,speculative_decoding_config=L.SpeculativeDecodingConfig(mode=L.SpeculativeDecodingMode.ON),cache_dir=os.path.dirname(os.path.abspath(sys.argv[1])));e.__enter__()
out=[];t0=time.time()
for m in S:
    c=e.create_conversation(system_message=P,sampler_config=L.SamplerConfig(top_k=1,temperature=0.0),max_output_tokens=170)
    with c:
        r=c.send_message(f"FROM: {m['sender']}\nSUBJECT: {m['subject']}\nMESSAGE:\n<<<\n{m['body']}\n>>>")
    t=r if isinstance(r,str) else ''.join(x.get('text','') for x in r['content'])
    d={k.strip():v.strip() for k,v in (l.split(':',1) for l in t.splitlines() if ':' in l)}
    src=(m['subject']+' '+m['body']).lower(); bad=[]
    if d.get('SPACE') not in m['space']: bad.append('space')
    if m['action'] is not None and (d.get('ACTION')=='YES')!=bool(m['action']): bad.append('action')
    if m['deadline'] and m['deadline'].lower() not in d.get('DEADLINE','').lower(): bad.append('deadline')
    if d.get('DEADLINE','NONE')!='NONE' and d['DEADLINE'].lower() not in src: bad.append('deadline-not-in-text')
    if m['urgent'] is not None and (d.get('URGENT')=='YES')!=bool(m['urgent']): bad.append('urgent')
    out.append(dict(id=m['id'],raw=t,bad=bad))
    print(m['id'],m['kind'],'OK' if not bad else bad,'|',' / '.join(d.get(k,'?') for k in('SPACE','ACTION','TASK','DEADLINE','URGENT','SUMMARY')),flush=True)
n=len(S)
for k in('space','action','deadline','deadline-not-in-text','urgent'): print(k,'wrong:',sum(k in o['bad'] for o in out),'of',n)
print('missed work:',[m['id'] for m,o in zip(S,out) if m['action'] and 'action' in o['bad']],'false alarms:',[m['id'] for m,o in zip(S,out) if m['action']==0 and 'action' in o['bad']],'secs',round(time.time()-t0))
json.dump(out,open(root+'/app/src/test/resources/'+sys.argv[2]+'_answers.json','w'),indent=1)
