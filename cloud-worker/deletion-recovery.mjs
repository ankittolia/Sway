// Internal only. Caller must derive userId from verified authentication.
export async function deletionRecovery(userId,action,env,fetcher=fetch){
  if(typeof userId!=='string'||! /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(userId)||!['begin','read','claim_revoke','revoked','claim_delete','finish'].includes(action))throw new Error('Invalid recovery request');
  const base=new URL(env.SUPABASE_URL);
  const key=env.SUPABASE_SERVER_KEY;
  if(base.protocol!=='https:'||!base.hostname.endsWith('.supabase.co')||base.username||base.password||base.port||typeof key!=='string'||!key)throw new Error('Recovery unavailable');
  const res=await fetcher(new URL('/rest/v1/rpc/sway_deletion_recovery',base),{
    method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),
    headers:{apikey:key,...(key.startsWith('eyJ')?{Authorization:'Bearer '+key}:{}),'Content-Type':'application/json'},
    body:JSON.stringify({p_user_id:userId,p_action:action})
  });
  if(!res.ok){await res.body?.cancel();throw new Error('Recovery unavailable');}
  const reader=res.body?.getReader();
  if(!reader)throw new Error('Recovery unavailable');
  let size=0,raw='';const decoder=new TextDecoder();
  try{
    while(true){const {done,value}=await reader.read();if(done)break;size+=value.byteLength;if(size>1024)throw new Error('Recovery unavailable');raw+=decoder.decode(value,{stream:true});}
    raw+=decoder.decode();
  }finally{await reader.cancel();reader.releaseLock();}
  const state=JSON.parse(raw);
  if(!['requested','revoking','revoked','deleting','claimed','missing','account_exists'].includes(state))throw new Error('Recovery unavailable');
  return state;
}
