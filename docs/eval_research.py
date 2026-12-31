"""Writes answers from the real sources saved in research.json. Usage: eval_research.py model.litertlm"""
import json,sys,os,time,litert_lm as L
L.set_min_log_severity(L.LogSeverity.ERROR)
R=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))+'/app/src/'
P=open(R+'main/assets/research.txt').read(); S=[s for s in json.load(open(R+'test/resources/research.json')) if s['p']]
with L.Engine(sys.argv[1],backend=L.Backend.CPU(),max_num_tokens=4096,cache_dir=os.path.dirname(os.path.abspath(sys.argv[1]))) as e:
  for s in S:
    t=time.time()
    with e.create_conversation(system_message=P,sampler_config=L.SamplerConfig(top_k=1,temperature=0.0),max_output_tokens=220) as c: r=c.send_message(s['prompt'])
    s['raw']=''.join(i.get('text','') for i in r['content']).strip(); print(s['q'],round(time.time()-t),'s |',s['raw'].replace('\n',' / '),flush=True)
json.dump(S,open(R+'test/resources/research_answers.json','w'),indent=1)
