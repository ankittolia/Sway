// Server-only helper. Not exposed by any route until identity binding and
// durable revocation/deletion recovery are implemented.
export async function revokeAppleAuthorization({code,clientId,clientSecret,expectedSubject},fetcher=fetch){
  if(typeof expectedSubject!=='string'||!expectedSubject||expectedSubject.length>255)throw new Error('Apple identity unavailable');
  if(typeof code!=='string'||!code||code.length>4096||typeof clientId!=='string'||!clientId||typeof clientSecret!=='string'||!clientSecret)throw new Error('Apple revocation unavailable');
  const post=(path,fields)=>fetcher('https://appleid.apple.com/auth/'+path,{
    method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),
    headers:{'Content-Type':'application/x-www-form-urlencoded'},
    body:new URLSearchParams({client_id:clientId,client_secret:clientSecret,...fields})
  });
  const exchange=await post('token',{grant_type:'authorization_code',code});
  if(!exchange.ok){await exchange.body?.cancel();throw new Error('Apple authorization exchange failed');}
  const reader=exchange.body?.getReader();
  if(!reader)throw new Error('Apple authorization response unavailable');
  const decoder=new TextDecoder();let size=0,raw='';
  try{
    while(true){
      const {done,value}=await reader.read();
      if(done)break;
      size+=value.byteLength;
      if(size>64000)throw new Error('Apple authorization response too large');
      raw+=decoder.decode(value,{stream:true});
    }
    raw+=decoder.decode();
  }finally{await reader.cancel();reader.releaseLock();}
  const result=JSON.parse(raw);
  // Apple returned this ID token directly over TLS from its fixed token endpoint.
  // It is not a client-supplied JWT. Require matching issuer, audience and subject.
  let claims;
  try{
    if(typeof result.id_token!=='string'||result.id_token.length>16384||result.id_token.split('.').length!==3)throw new Error();
    claims=JSON.parse(atob(result.id_token.split('.')[1].replace(/-/g,'+').replace(/_/g,'/')));
  }catch{throw new Error('Apple identity unavailable');}
  const now=Math.floor(Date.now()/1000);
  if(claims.iss!=='https://appleid.apple.com'||claims.aud!==clientId||claims.sub!==expectedSubject||!Number.isInteger(claims.exp)||claims.exp<=now)throw new Error('Apple identity mismatch');
  const token=result.refresh_token||result.access_token;
  if(typeof token!=='string'||!token||token.length>16384)throw new Error('Apple revocation token unavailable');
  const revoked=await post('revoke',{token,token_type_hint:result.refresh_token?'refresh_token':'access_token'});
  await revoked.body?.cancel();
  if(!revoked.ok)throw new Error('Apple revocation failed');
}
