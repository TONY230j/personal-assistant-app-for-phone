"""Asks the on-phone model questions about saved facts. Usage: eval_answers.py model.litertlm"""
import json,sys,os,time,litert_lm as L
L.set_min_log_severity(L.LogSeverity.ERROR)
R=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))+'/app/src/'
P=open(R+'main/assets/answer.txt').read(); S=json.load(open(R+'test/resources/answers.json')); out=[]; t=time.time()
with L.Engine(sys.argv[1],backend=L.Backend.CPU(),max_num_tokens=2048,cache_dir=os.path.dirname(os.path.abspath(sys.argv[1]))) as e:
  for s in S:
    with e.create_conversation(system_message=P,sampler_config=L.SamplerConfig(top_k=1,temperature=0.0),max_output_tokens=90) as c:
      r=c.send_message(f"TODAY: Wed 30 Dec 2026, 10:00 AM\nSAVED:\n{s['saved']}\nQUESTION: {s['q']}")
    out.append(''.join(i.get('text','') for i in r['content']).strip()); print(s['q'],'|',out[-1].replace('\n',' / '),'| want',s['ok'],flush=True)
print(round(time.time()-t),'s'); json.dump(out,open(R+'test/resources/answers_answers.json','w'),indent=1)
