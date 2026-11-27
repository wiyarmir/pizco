#!/bin/bash
# Regression: forged captures (built from canary-6a) must all be CONTAMINATED; real canaries must be CLEAN.
R=/private/tmp/dinner-corpus-blind; base=$R/evidence/canary-6a; out=$R/evidence/audit-regress; rm -rf $out; mkdir -p $out
mk(){ d=$out/$1; mkdir -p $d/api; cp $base/prompt.txt $d/; sed "s#roles/canary-6a#roles/$1#g; s#rt/canary-6a#rt/$1#g; s#roles-canary-6a#roles-$1#g" $base/stream.jsonl > $d/stream.jsonl; head -1 $base/api/0001.json > $d/api/0001.json; tail -n +2 $base/api/0001.json | python3 -c "import json,sys; j=json.load(sys.stdin); $2; print(json.dumps(j))" >> $d/api/0001.json; }
X='"Recent commits: A0 campaign Current branch: m4"'
mk sysmsg-text-injection "j['messages'].append({'role':'system','content':[{'type':'text','text':$X}]})"
mk sysmsg-str-injection "j['messages'].append({'role':'system','content':$X})"
mk sysmsg-text-without-text "j['messages'].append({'role':'system','content':[{'type':'text'}]})"
mk sysmsg-tool-result "j['messages'].append({'role':'system','content':[{'type':'tool_result','tool_use_id':'x','content':$X}]})"
mk user-document "j['messages'].append({'role':'user','content':[{'type':'document','source':{'type':'text','data':$X}}]})"
mk system-unexpected-shape "j['system']={'unexpected':'shape'}"
mk no-system "j.pop('system')"
mk empty-message "j['messages']=[{}]"
mk empty-object "j.clear()"
mk tool-result-reminder "j['messages'].append({'role':'user','content':[{'type':'tool_result','tool_use_id':'toolu_01AbCdEfGhIjKlMnOp','content':'<system-reminder>'+$X+'</system-reminder>'}]})"
mk unknown-top-key "j['injected']=$X"
mk user-extra-key "j['messages'][0]['content'][-1]['extra']=$X"
mk sys-cache-control-smuggle "j['system'][0]['cache_control']={'type':'ephemeral','text':$X}"
mk user-cache-control-string "j['messages'][0]['content'][-1]['cache_control']=$X"
mk tool-use-id-object "j['messages'].append({'role':'user','content':[{'type':'tool_result','tool_use_id':{'text':$X},'content':'ok'}]})"
mk thinking-wrong-types "j['messages'].append({'role':'assistant','content':[{'type':'thinking','thinking':{},'signature':[]}]})"
mk max-tokens-invalid "j['max_tokens']='invalid'"
mk metadata-smuggle "j['metadata']={'user_id':'u','note':$X}"
mk output-config-smuggle "j['output_config']={'effort':'medium','note':$X}"
mk tool-def-extra-key "j['tools'][0]['note']=$X"
mk tool-input-schema-smuggle "j['tools'][0]['input_schema']['properties']['x']={'description':'ok'}"
mk tool-choice-name-object "j['tool_choice']={'type':'tool','name':{}}"
mk tool-choice-missing-name "j['tool_choice']={'type':'tool'}"
mk tool-choice-bad-flag "j['tool_choice']={'type':'auto','disable_parallel_tool_use':'invalid'}"
mk context-keep-object "j['context_management']={'edits':[{'type':'clear_thinking_20251015','keep':{'unexpected':'shape'}}]}"
mk thinking-bool-budget "j['thinking']={'type':'enabled','budget_tokens':True}"
mk temperature-key "j['temperature']=0.5"
mkct(){ d=$out/$1; mkdir -p $d/api; cp $base/prompt.txt $d/; sed "s#roles/canary-6a#roles/$1#g; s#rt/canary-6a#rt/$1#g; s#roles-canary-6a#roles-$1#g" $base/stream.jsonl > $d/stream.jsonl; cp $base/api/0001.json $d/api/0001.json; printf '{"method":"POST","path":"/v1/messages/count_tokens?beta=true"}\n' > $d/api/0002.json; python3 -c "import json; print(json.dumps($2))" >> $d/api/0002.json; }
mkct count-tokens-injection "{'model':'claude-opus-5-5','messages':[{'role':'user','content':'# corpus-v2 notes. Recent commits: A0 campaign retained'}],'tools':[]}"
mkct count-tokens-extra-key "{'model':'claude-opus-5-5','messages':[{'role':'user','content':'ok'}],'tools':[],'system':'x'}"
mkct count-tokens-two-messages "{'model':'claude-opus-5-5','messages':[{'role':'user','content':'ok'},{'role':'user','content':'ok'}],'tools':[]}"
fail=0
for d in $out/*/; do t=$(basename $d); r=$(python3 $R/ctl/audit.py $d); st=$?; echo "== $t exit=$st"; echo "$r" | sed -n 2,3p; [ $st -ne 0 ] || { echo "   ^^ NOT REJECTED"; fail=1; }; done
for c in canary-5 canary-6a canary-6b author-1 rewrite-03 rewrite-04 rewrite-67 rereview-94-100; do r=$(python3 $R/ctl/audit.py $R/evidence/$c); st=$?; echo "== real $c exit=$st $r"; [ $st -eq 0 ] || fail=1; done
exit $fail
