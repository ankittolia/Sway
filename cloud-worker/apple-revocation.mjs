// Server-only helper. Not exposed by any route until identity binding and
// durable revocation/deletion recovery are implemented.
export async function revokeAppleAuthorization({code,clientId,clientSecret},fetcher=fetch){
  if(typeof code!=='string'||!code||code.length>4096||typeof clientId!=='string'||!clientId||typeof clientSecret!=='string'||!clientSecret)throw new Error('Apple revocation unavailable');
  const post=(path,fields)=>fetcher('https://appleid.apple.com/auth/'+path,{
    method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),
    headers:{'Content-Type':'application/x-www-form-urlencoded'},
    body:new URLSearchParams({client_id:clientId,client_secret:clientSecret,...fields})
  });
  const exchange=await post('token',{grant_type:'authorization_code',code});
  if(!exchange.ok){await exchange.body?.cancel();throw new Error('Apple authorization exchange failed');}
  const result=await exchange.json();
  const token=result.refresh_token||result.access_token;
  if(typeof token!=='string'||!token||token.length>16384)throw new Error('Apple revocation token unavailable');
  const revoked=await post('revoke',{token,token_type_hint:result.refresh_token?'refresh_token':'access_token'});
  await revoked.body?.cancel();
  if(!revoked.ok)throw new Error('Apple revocation failed');
}
