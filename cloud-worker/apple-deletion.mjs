// Internal orchestration only. The caller must authenticate and freshly verify
// the user, derive the Apple subject from provider identity, and confirm intent.
// Ambiguous external outcomes deliberately require assisted reconciliation.
export async function completeAppleDeletion({userId,expectedSubject,code}, {recover,revoke,remove}){
  if(typeof userId!=='string'||!userId||typeof expectedSubject!=='string'||!expectedSubject)throw new Error('Verified identity required');
  let stage=await recover(userId,'begin');
  if(stage==='requested'){
    if(typeof code!=='string'||!code)return 'reauth_required';
    if(await recover(userId,'claim_revoke')!=='claimed')return 'assisted';
    try{
      await revoke({code,expectedSubject});
      stage=await recover(userId,'revoked');
    }catch{return 'assisted';}
  }
  if(stage!=='revoked')return 'assisted';
  if(await recover(userId,'claim_delete')!=='claimed')return 'assisted';
  try{
    await remove(userId);
    return await recover(userId,'finish')==='missing'?'deleted':'assisted';
  }catch{return 'assisted';}
}
