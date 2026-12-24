import {completeAppleDeletion} from './apple-deletion.mjs';
import {deletionRecovery} from './deletion-recovery.mjs';
import {revokeAppleAuthorization} from './apple-revocation.mjs';
import {createCatalog,catalogConfigured,guestCatalogConfigured,profile} from './catalog.mjs';
import {catalogPreview} from './catalog-preview.mjs';
import {approvedGarments} from './approved-garments.mjs';
// SWAY sample-only development gateway. Never log photos, tokens or upstream responses.
const ORIGIN = 'https://fashn-ai-fashn-vton-1-5.hf.space';
const API = ORIGIN + '/gradio_api';
const MAX_IMAGE=2_000_000, MAX_BODY=4_100_000, MAX_RESULT=8_000_000;
const headers = {'Cache-Control':'no-store','X-Content-Type-Options':'nosniff'};
const json=(status,body)=>new Response(JSON.stringify(body),{status,headers:{...headers,'Content-Type':'application/json'}});
class GatewayError extends Error { constructor(status,message){super(message);this.status=status;} }
async function matches(a,b){
  const enc=new TextEncoder();
  const [x,y]=await Promise.all([a,b].map(s=>crypto.subtle.digest('SHA-256',enc.encode(s))));
  const aa=new Uint8Array(x),bb=new Uint8Array(y);let difference=0;
  for(let i=0;i<aa.length;i++)difference|=aa[i]^bb[i];
  return difference===0;
}
async function validPhoto(file){
  if(!(file instanceof File)||file.type!=='image/jpeg'||file.size<4||file.size>MAX_IMAGE)return false;
  const bytes=new Uint8Array(await file.slice(0,3).arrayBuffer());
  return bytes[0]===255&&bytes[1]===216&&bytes[2]===255;
}
async function boundedText(response,max=100_000){
  if(!response.body)throw new GatewayError(502,'Empty provider response');
  const reader=response.body.getReader();const decoder=new TextDecoder();let size=0,text='';
  try {for(;;){const {done,value}=await reader.read();if(done)break;size+=value.byteLength;if(size>max)throw new GatewayError(502,'Oversized provider response');text+=decoder.decode(value,{stream:true});}return text+decoder.decode();}
  finally{await reader.cancel().catch(()=>{});}
}
async function fetchApprovedGarment(entry,fetcher){
  const res=await fetcher(entry.image_url,{redirect:'error',signal:AbortSignal.timeout(12000),headers:{Accept:'image/jpeg'}});
  if(!res.ok||!res.body||res.headers.get('Content-Type')?.split(';')[0]!=='image/jpeg'||Number(res.headers.get('Content-Length')||0)>MAX_IMAGE){
    await res.body?.cancel();throw new GatewayError(502,'Approved garment photo is currently unavailable.');
  }
  const reader=res.body.getReader();let size=0;const parts=[];
  try{for(;;){const {done,value}=await reader.read();if(done)break;size+=value.byteLength;if(size>MAX_IMAGE)throw new GatewayError(502,'Approved garment photo is too large.');parts.push(value);}}
  finally{await reader.cancel().catch(()=>{});}
  const file=new File(parts,'garment.jpg',{type:'image/jpeg'});
  if(!await validPhoto(file))throw new GatewayError(502,'Approved garment photo is invalid.');
  return file;
}
async function gradio(person,garment,category,photoType,env,fetcher){
  const signal=AbortSignal.timeout(180_000);
  const auth={Authorization:'Bearer '+env.HF_TOKEN};
  async function call(path,init={}){
    const res=await fetcher(API+path,{...init,signal,redirect:'error',headers:{...auth,...init.headers}});
    if(!res.ok){await res.body?.cancel();throw new GatewayError(res.status===429?429:502,res.status===429?'Free GPU quota is busy or exhausted. Try again later.':'Try-on provider unavailable.');}return res;
  }
  const uploads=new FormData();uploads.append('files',person,'person.jpg');uploads.append('files',garment,'garment.jpg');
  const paths=JSON.parse(await boundedText(await call('/upload',{method:'POST',body:uploads})));
  if(!Array.isArray(paths)||paths.length!==2||paths.some(p=>typeof p!=='string'||!p.startsWith('/tmp/')))throw new GatewayError(502,'Unexpected upload response');
  const file=path=>({path,meta:{_type:'gradio.FileData'}});
  const endpoint='/call/'+(env.HF_API_NAME||'try_on');
  if(!/^\/call\/[a-zA-Z0-9_]+$/.test(endpoint))throw new GatewayError(503,'Invalid provider configuration');
  const queued=JSON.parse(await boundedText(await call(endpoint,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({data:[file(paths[0]),file(paths[1]),category,photoType,50,1.5,42,true]})})));
  if(typeof queued.event_id!=='string'||!/^[-a-zA-Z0-9_]{1,128}$/.test(queued.event_id))throw new GatewayError(502,'Unexpected provider job');
  const events=await boundedText(await call(endpoint+'/'+queued.event_id));
  const complete=events.replace(/\r\n/g,'\n').split('\n\n').find(s=>s.split('\n').some(l=>l.trim()==='event: complete'));
  if(!complete)throw new GatewayError(502,'GPU job did not complete. Free quota may be exhausted.');
  const result=JSON.parse(complete.split('\n').filter(l=>l.startsWith('data:')).map(l=>l.slice(5).trim()).join('\n'));
  const url=new URL(result?.[0]?.url||'',ORIGIN);
  if(url.origin!==ORIGIN||!url.pathname.startsWith('/gradio_api/file=')||url.username||url.password)throw new GatewayError(502,'Unexpected provider image URL');
  const image=await fetcher(url,{headers:auth,redirect:'error',signal});
  return imageResponse(image);
}
async function imageResponse(image){
  const mime=image.headers.get('Content-Type')?.split(';')[0];
  const len=Number(image.headers.get('Content-Length')||0);
  if(!image.ok||!image.body||!['image/png','image/jpeg','image/webp'].includes(mime)||len>MAX_RESULT){await image.body?.cancel();throw new GatewayError(502,'Invalid provider image');}
  let total=0;const stream=image.body.pipeThrough(new TransformStream({transform(chunk,controller){total+=chunk.byteLength;if(total>MAX_RESULT){controller.error('Image too large');return;}controller.enqueue(chunk);}}));
  return new Response(stream,{headers:{...headers,'Content-Type':mime,'X-Sway-Preview':'appearance-only'}});
}

// Provider selection is explicit. Never silently send a photo to a different host.
function checkedURL(value,domain){
  try{ const url=new URL(value);if(url.protocol!=='https:'||url.username||url.password||url.port||!url.hostname.endsWith(domain)||url.search||url.hash)return null;return url; }catch{return null;}
}
function configured(env){
  if(env.SWAY_SAMPLE_ONLY!=='true')return false;
  if((env.SWAY_PROVIDER||'huggingface')==='huggingface')return !!env.HF_TOKEN&&typeof env.SWAY_DEV_TOKEN==='string'&&env.SWAY_DEV_TOKEN.length>=32;
  if(env.SWAY_PROVIDER==='hf-dedicated')return env.SWAY_BETA_ENABLED==='true'&&!!checkedURL(env.HF_DEDICATED_URL,'.hf.space')&&typeof env.HF_DEDICATED_KEY==='string'&&env.HF_DEDICATED_KEY.length>=32&&!!env.HF_TOKEN&&!!checkedURL(env.SUPABASE_URL,'.supabase.co')&&!!env.SUPABASE_SERVER_KEY;
  return false;
}
// Account tokens are distinct from sample-only beta installation tokens.
async function accountEmail(request,env,fetcher,verify){
  const base=checkedURL(env.SUPABASE_URL,'.supabase.co');
  if(env.SWAY_ACCOUNTS_ENABLED!=='true'||!base||!env.SUPABASE_PUBLIC_KEY||!env.CATALOG_CLIENT_LIMIT||!env.CATALOG_EDGE_LIMIT)return json(503,{error:'Accounts are not enabled'});
  const ip=request.headers.get('CF-Connecting-IP');
  if(!ip||ip.length>64)return json(503,{error:'Account service unavailable'});
  try{
    const client=await env.CATALOG_CLIENT_LIMIT.limit({key:'account:'+ip});
    const edge=await env.CATALOG_EDGE_LIMIT.limit({key:'account-email'});
    if(!client.success||!edge.success)return json(429,{error:'Please wait before trying again'});
    if(request.headers.get('Content-Type')?.split(';')[0]!=='application/json')return json(415,{error:'Expected JSON'});
    const input=JSON.parse(await boundedText(request,2048));
    const email=typeof input.email==='string'?input.email.trim():'';
    if(email.length>254||! /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email))return json(400,{error:'Enter a valid email'});
    if(verify&&(typeof input.code!=='string'||! /^\d{6}$/.test(input.code)))return json(400,{error:'Enter the six-digit code'});
    const payload=verify?{email,token:input.code,type:'email'}:{email,create_user:true};
    const res=await fetcher(new URL(verify?'/auth/v1/verify':'/auth/v1/otp',base),{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),headers:{apikey:env.SUPABASE_PUBLIC_KEY,'Content-Type':'application/json'},body:JSON.stringify(payload)});
    if(!res.ok){await res.body?.cancel();return json(res.status===429?429:res.status>=500?503:400,{error:verify?'Code invalid or expired. Request a new code.':'Unable to send code. Try again later.'});}
    if(!verify){await res.body?.cancel();return json(200,{status:'sent'});}
    const session=JSON.parse(await boundedText(res,64000));
    if(typeof session.access_token!=='string'||typeof session.refresh_token!=='string'||typeof session.expires_in!=='number')return json(503,{error:'Account service unavailable'});
    return json(200,{access_token:session.access_token,refresh_token:session.refresh_token,expires_in:session.expires_in});
  }catch{return json(503,{error:'Account service unavailable'});}
}
async function accountSocial(request,env,fetcher,provider){
  const enabled=provider==='google'?env.SWAY_GOOGLE_SIGNIN_ENABLED:env.SWAY_APPLE_SIGNIN_ENABLED;
  const base=checkedURL(env.SUPABASE_URL,'.supabase.co');
  if(env.SWAY_ACCOUNTS_ENABLED!=='true'||enabled!=='true'||!base||!env.SUPABASE_PUBLIC_KEY||!env.CATALOG_CLIENT_LIMIT||!env.CATALOG_EDGE_LIMIT)return json(503,{error:'Social sign-in is not enabled'});
  const ip=request.headers.get('CF-Connecting-IP');
  if(!ip||ip.length>64)return json(503,{error:'Account service unavailable'});
  try{
    const client=await env.CATALOG_CLIENT_LIMIT.limit({key:'account-'+provider+':'+ip});
    const edge=await env.CATALOG_EDGE_LIMIT.limit({key:'account-'+provider});
    if(!client.success||!edge.success)return json(429,{error:'Please wait before trying again'});
    if(request.headers.get('Content-Type')?.split(';')[0]!=='application/json')return json(415,{error:'Expected JSON'});
    let input;
    try{input=JSON.parse(await boundedText(request,16384));}catch{return json(400,{error:'Invalid request'});}
    if(typeof input?.id_token!=='string'||input.id_token.length>12000||! /^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/.test(input.id_token)||typeof input.nonce!=='string'||! /^[A-Za-z0-9_-]{32,128}$/.test(input.nonce))return json(400,{error:'Invalid provider credential'});
    const res=await fetcher(new URL('/auth/v1/token?grant_type=id_token',base),{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),headers:{apikey:env.SUPABASE_PUBLIC_KEY,'Content-Type':'application/json'},body:JSON.stringify({provider,id_token:input.id_token,nonce:input.nonce})});
    if(!res.ok){await res.body?.cancel();return json(res.status===429?429:res.status>=500?503:401,{error:'Social sign-in unavailable'});}
    const session=JSON.parse(await boundedText(res,64000));
    if(typeof session.access_token!=='string'||!session.access_token||typeof session.refresh_token!=='string'||!session.refresh_token||typeof session.expires_in!=='number'||session.expires_in<=0)return json(503,{error:'Account service unavailable'});
    return json(200,{access_token:session.access_token,refresh_token:session.refresh_token,expires_in:session.expires_in});
  }catch{return json(503,{error:'Account service unavailable'});}
}
async function accountLifecycle(request,env,fetcher,logout){
  const base=checkedURL(env.SUPABASE_URL,'.supabase.co');
  if(env.SWAY_ACCOUNTS_ENABLED!=='true'||!base||!env.SUPABASE_PUBLIC_KEY||!env.CATALOG_CLIENT_LIMIT||!env.CATALOG_EDGE_LIMIT)return json(503,{error:'Accounts are not enabled'});
  const ip=request.headers.get('CF-Connecting-IP');
  if(!ip||ip.length>64)return json(503,{error:'Account service unavailable'});
  try{
    const client=await env.CATALOG_CLIENT_LIMIT.limit({key:'account-lifecycle:'+ip});
    const edge=await env.CATALOG_EDGE_LIMIT.limit({key:'account-lifecycle'});
    if(!client.success||!edge.success)return json(429,{error:'Please wait before trying again'});
    const headers={apikey:env.SUPABASE_PUBLIC_KEY,'Content-Type':'application/json'};
    let body;
    if(logout){
      const auth=request.headers.get('Authorization')||'';
      if(auth.length>8192||!/^Bearer [A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/.test(auth))return json(401,{error:'Invalid account session'});
      if(request.body!==null)return json(400,{error:'Unexpected request body'});
      headers.Authorization=auth;
    }else{
      if(request.headers.get('Content-Type')?.split(';')[0]!=='application/json')return json(415,{error:'Expected JSON'});
      let input;
      try{input=JSON.parse(await boundedText(request,2048));}catch{return json(400,{error:'Invalid request'});}
      if(typeof input?.refresh_token!=='string'||! /^[A-Za-z0-9_-]{1,1024}$/.test(input.refresh_token))return json(400,{error:'Invalid refresh token'});
      body=JSON.stringify({refresh_token:input.refresh_token});
    }
    const res=await fetcher(new URL(logout?'/auth/v1/logout?scope=local':'/auth/v1/token?grant_type=refresh_token',base),{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),headers,body});
    if(!res.ok){await res.body?.cancel();return json(res.status===429?429:res.status>=500?503:401,{error:'Account session unavailable'});}
    if(logout){await res.body?.cancel();return json(200,{status:'signed_out'});}
    const session=JSON.parse(await boundedText(res,64000));
    if(typeof session.access_token!=='string'||typeof session.refresh_token!=='string'||typeof session.expires_in!=='number')return json(503,{error:'Account service unavailable'});
    return json(200,{access_token:session.access_token,refresh_token:session.refresh_token,expires_in:session.expires_in});
  }catch{return json(503,{error:'Account service unavailable'});}
}
async function accountDelete(request,env,fetcher){
  const base=checkedURL(env.SUPABASE_URL,'.supabase.co');
  if(env.SWAY_ACCOUNTS_ENABLED!=='true'||env.SWAY_ACCOUNT_DELETION_ENABLED!=='true'||!base||!env.SUPABASE_PUBLIC_KEY||!env.SUPABASE_SERVER_KEY||!env.CATALOG_CLIENT_LIMIT||!env.CATALOG_EDGE_LIMIT)return json(503,{error:'Account deletion is not enabled'});
  const auth=request.headers.get('Authorization')||'';
  if(auth.length>8192||!/^Bearer [A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/.test(auth))return json(401,{error:'Invalid account session'});
  const ip=request.headers.get('CF-Connecting-IP');
  if(!ip||ip.length>64)return json(503,{error:'Account service unavailable'});
  try{
    const client=await env.CATALOG_CLIENT_LIMIT.limit({key:'account-delete:'+ip});
    const edge=await env.CATALOG_EDGE_LIMIT.limit({key:'account-delete'});
    if(!client.success||!edge.success)return json(429,{error:'Please wait before trying again'});
    if(request.headers.get('Content-Type')?.split(';')[0]!=='application/json')return json(415,{error:'Expected JSON'});
    let input;
    try{input=JSON.parse(await boundedText(request,8192));}catch{return json(400,{error:'Invalid request'});}
    if(input?.confirm!=='DELETE'||Object.keys(input).some(k=>!['confirm','apple_code'].includes(k)))return json(400,{error:'Explicit confirmation required'});
    const res=await fetcher(new URL('/auth/v1/user',base),{redirect:'error',signal:AbortSignal.timeout(10000),headers:{Authorization:auth,apikey:env.SUPABASE_PUBLIC_KEY}});
    if(!res.ok){await res.body?.cancel();return json(res.status===401||res.status===403?401:503,{error:'Account session unavailable'});}
    const user=JSON.parse(await boundedText(res,64000));
    if(typeof user.id!=='string'||! /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(user.id)||user.is_anonymous!==false)return json(401,{error:'Invalid account session'});
    // Supabase returns the authenticated user's last successful sign-in, not JWT refresh time.
    // This is an account-level freshness gate, not a session-bound reauthentication proof.
    const signedIn=typeof user.last_sign_in_at==='string'?Date.parse(user.last_sign_in_at):NaN;
    const age=Date.now()-signedIn;
    if(!Number.isFinite(age)||age<0||age>5*60*1000)return json(403,{error:'Sign in again before deleting your account'});
    // Only inspect claims after the provider has validated this exact bearer token.
    // AMR timestamps describe authentication, unlike iat which changes on refresh.
    let claims;
    try{
      const payload=auth.slice(7).split('.')[1].replace(/-/g,'+').replace(/_/g,'/');
      claims=JSON.parse(atob(payload));
    }catch{return json(403,{error:'Sign in again before deleting your account'});}
    const now=Math.floor(Date.now()/1000);
    const fresh=Array.isArray(claims?.amr)&&claims.amr.some(entry=>
      ['otp','oauth'].includes(entry?.method)&&Number.isInteger(entry.timestamp)&&entry.timestamp<=now&&entry.timestamp>=now-300);
    if(claims?.sub!==user.id||typeof claims.session_id!=='string'||! /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(claims.session_id)||!fresh)return json(403,{error:'Sign in again before deleting your account'});
    const apple=user.identities?.filter?.(i=>i?.provider==='apple');
    if(Array.isArray(apple)&&apple.length){
      if(env.SWAY_APPLE_DELETION_ENABLED!=='true'||!env.APPLE_CLIENT_ID||!env.APPLE_CLIENT_SECRET||apple.length!==1||user.identities.some(i=>!['apple','email','google'].includes(i?.provider)))return json(409,{error:'Account requires assisted deletion'});
      const subject=apple[0]?.identity_data?.sub;
      if(typeof subject!=='string'||!subject||subject.length>255)return json(409,{error:'Account requires assisted deletion'});
      if(input.apple_code!==undefined&&(typeof input.apple_code!=='string'||!input.apple_code||input.apple_code.length>4096))return json(400,{error:'Invalid authorization code'});
      const key=env.SUPABASE_SERVER_KEY;
      const result=await completeAppleDeletion({userId:user.id,expectedSubject:subject,code:input.apple_code},{
        recover:(id,action)=>deletionRecovery(id,action,env,fetcher),
        revoke:({code,expectedSubject})=>revokeAppleAuthorization({code,expectedSubject,clientId:env.APPLE_CLIENT_ID,clientSecret:env.APPLE_CLIENT_SECRET},fetcher),
        remove:async(id)=>{
          const response=await fetcher(new URL('/auth/v1/admin/users/'+id,base),{method:'DELETE',redirect:'error',signal:AbortSignal.timeout(10000),headers:{apikey:key,...(key.startsWith('eyJ')?{Authorization:'Bearer '+key}:{})}});
          await response.body?.cancel();
          if(!response.ok)throw new Error('Deletion unconfirmed');
        }
      });
      return result==='deleted'?json(200,{status:'deleted'}):result==='reauth_required'?json(403,{error:'Apple authorization required',code:'apple_authorization_required'}):json(409,{error:'Account requires assisted deletion'});
    }
    if(Object.keys(input).length!==1)return json(400,{error:'Invalid request'});
    // Other unsupported identities remain assisted-only.
    if(!Array.isArray(user.identities)||!user.identities.length||user.identities.some(i=>!['email','google'].includes(i?.provider)))return json(409,{error:'Account requires assisted deletion'});
    const key=env.SUPABASE_SERVER_KEY;
    const deleted=await fetcher(new URL('/auth/v1/admin/users/'+user.id,base),{method:'DELETE',redirect:'error',signal:AbortSignal.timeout(10000),headers:{apikey:key,...(key.startsWith('eyJ')?{Authorization:'Bearer '+key}:{})}});
    await deleted.body?.cancel();
    if(!deleted.ok)return json(503,{error:'Account deletion could not be confirmed'});
    return json(200,{status:'deleted'});
  }catch{return json(503,{error:'Account deletion could not be confirmed'});}
}
async function accountPreferences(request,env,fetcher){
  if(env.SWAY_PREFERENCES_ENABLED!=='true'||!env.SUPABASE_SERVER_KEY||!env.CATALOG_CLIENT_LIMIT||!env.CATALOG_EDGE_LIMIT)return json(503,{error:'Cloud preferences unavailable'});
  const ip=request.headers.get('CF-Connecting-IP');
  if(!ip||ip.length>64)return json(503,{error:'Cloud preferences unavailable'});
  try{
    if(!(await env.CATALOG_CLIENT_LIMIT.limit({key:'preferences:'+ip})).success||!(await env.CATALOG_EDGE_LIMIT.limit({key:'preferences'})).success)return json(429,{error:'Please wait'});
    const verified=await accountSession(request,env,fetcher);
    if(!verified.ok)return verified;
    const {id}=await verified.json();
    if(!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id))return json(401,{error:'Invalid session'});
    const key=env.SUPABASE_SERVER_KEY;
    const headers={apikey:key,...(key.startsWith('eyJ')?{Authorization:'Bearer '+key}:{}),'Content-Type':'application/json'};
    const base=checkedURL(env.SUPABASE_URL,'.supabase.co');
    let url,init={headers,redirect:'error',signal:AbortSignal.timeout(10000)};
    if(request.method==='GET'){
      url=new URL('/rest/v1/sway_shopping_preferences',base);url.searchParams.set('user_id','eq.'+id);url.searchParams.set('select','audience,revision');
    }else{
      if(request.headers.get('Content-Type')?.split(';')[0]!=='application/json')return json(415,{error:'Expected JSON'});
      let body;try{body=JSON.parse(await boundedText(request,1024));}catch{return json(400,{error:'Invalid preferences'});}
      if(!body||Object.keys(body).length!==2||!['All','Men','Women'].includes(body.audience)||!Number.isInteger(body.revision)||body.revision<0||body.revision>=2147483647)return json(400,{error:'Invalid preferences'});
      url=new URL('/rest/v1/rpc/sway_write_shopping_preferences',base);init={...init,method:'POST',body:JSON.stringify({p_user_id:id,p_audience:body.audience,p_revision:body.revision})};
    }
    const res=await fetcher(url,init);
    if(!res.ok){await res.body?.cancel();return json(503,{error:'Cloud preferences unavailable'});}
    const result=JSON.parse(await boundedText(res,2048));
    const row=request.method==='GET'?(Array.isArray(result)&&result.length<=1?result[0]||{audience:null,revision:0}:null):result;
    if(!row||!Number.isInteger(row.revision)||row.revision<0||!(row.revision===0&&row.audience===null)&&!['All','Men','Women'].includes(row.audience))return json(503,{error:'Cloud preferences unavailable'});
    if(request.method==='PUT'&&typeof row.conflict!=='boolean')return json(503,{error:'Cloud preferences unavailable'});
    return json(row.conflict===true?409:200,{audience:row.audience,revision:row.revision});
  }catch{return json(503,{error:'Cloud preferences unavailable'});}
}
async function accountCollection(request,env,fetcher){
  if(env.SWAY_COLLECTION_ENABLED!=='true'||!env.SUPABASE_SERVER_KEY||!env.CATALOG_CLIENT_LIMIT||!env.CATALOG_EDGE_LIMIT)return json(503,{error:'Cloud collection unavailable'});
  const ip=request.headers.get('CF-Connecting-IP');
  if(!ip||ip.length>64)return json(503,{error:'Cloud collection unavailable'});
  try{
    if(!(await env.CATALOG_CLIENT_LIMIT.limit({key:'collection:'+ip})).success||!(await env.CATALOG_EDGE_LIMIT.limit({key:'collection'})).success)return json(429,{error:'Please wait'});
    const verified=await accountSession(request,env,fetcher);
    if(!verified.ok)return verified;
    const {id}=await verified.json();
    if(!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id))return json(401,{error:'Invalid session'});
    const key=env.SUPABASE_SERVER_KEY;
    const headers={apikey:key,...(key.startsWith('eyJ')?{Authorization:'Bearer '+key}:{}),'Content-Type':'application/json'};
    const base=checkedURL(env.SUPABASE_URL,'.supabase.co');
    const params=new URL(request.url).searchParams;
    if(new URL(request.url).pathname==='/v1/account/collection'){
      const after=params.get('after');
      if(after!==null&&(!after||after.length>256||/[\x00-\x1f\x7f]/.test(after)))return json(400,{error:'Invalid cursor'});
      const url=new URL('/rest/v1/sway_saved_items',base);
      url.searchParams.set('user_id','eq.'+id);
      url.searchParams.set('saved','eq.true');
      url.searchParams.set('select','item_id,revision');
      url.searchParams.set('order','item_id.asc');
      url.searchParams.set('limit','101');
      if(after!==null)url.searchParams.set('item_id','gt.'+after);
      const res=await fetcher(url,{headers,redirect:'error',signal:AbortSignal.timeout(10000)});
      if(!res.ok){await res.body?.cancel();return json(503,{error:'Cloud collection unavailable'});}
      const rows=JSON.parse(await boundedText(res,200000));
      if(!Array.isArray(rows)||rows.length>101||rows.some(r=>typeof r.item_id!=='string'||!r.item_id||r.item_id.length>256||!Number.isInteger(r.revision)||r.revision<1))return json(503,{error:'Cloud collection unavailable'});
      const items=rows.slice(0,100).map(r=>({id:r.item_id,revision:r.revision}));
      return json(200,{items,next_cursor:rows.length>100?items[99].id:null});
    }
    const item=params.get('item');
    if(typeof item!=='string'||!item||item.length>256||/[\x00-\x1f\x7f]/.test(item))return json(400,{error:'Invalid item'});
    let url,init={headers,redirect:'error',signal:AbortSignal.timeout(10000)};
    if(request.method==='GET'){
      url=new URL('/rest/v1/sway_saved_items',base);url.searchParams.set('user_id','eq.'+id);url.searchParams.set('item_id','eq.'+item);url.searchParams.set('select','saved,revision');
    }else{
      if(request.headers.get('Content-Type')?.split(';')[0]!=='application/json')return json(415,{error:'Expected JSON'});
      let body;try{body=JSON.parse(await boundedText(request,1024));}catch{return json(400,{error:'Invalid item'});}
      if(!body||Object.keys(body).length!==2||typeof body.saved!=='boolean'||!Number.isInteger(body.revision)||body.revision<0||body.revision>=2147483647)return json(400,{error:'Invalid item'});
      url=new URL('/rest/v1/rpc/sway_write_saved_item',base);init={...init,method:'POST',body:JSON.stringify({p_user_id:id,p_item_id:item,p_saved:body.saved,p_revision:body.revision})};
    }
    const res=await fetcher(url,init);
    if(!res.ok){await res.body?.cancel();return json(503,{error:'Cloud collection unavailable'});}
    const result=JSON.parse(await boundedText(res,2048));
    const row=request.method==='GET'?(Array.isArray(result)&&result.length<=1?result[0]||{saved:false,revision:0}:null):result;
    if(!row||typeof row.saved!=='boolean'||!Number.isInteger(row.revision)||row.revision<0||(request.method==='PUT'&&typeof row.conflict!=='boolean'))return json(503,{error:'Cloud collection unavailable'});
    return json(row.conflict===true?409:200,{saved:row.saved,revision:row.revision});
  }catch{return json(503,{error:'Cloud collection unavailable'});}
}
async function accountSession(request,env,fetcher){
  const base=checkedURL(env.SUPABASE_URL,'.supabase.co');
  if(env.SWAY_ACCOUNTS_ENABLED!=='true'||!base||!env.SUPABASE_PUBLIC_KEY)return json(503,{error:'Accounts are not enabled'});
  const auth=request.headers.get('Authorization')||'';
  if(auth.length>8192||!/^Bearer [A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$/.test(auth))return json(401,{error:'Invalid account session'});
  try{
    const res=await fetcher(new URL('/auth/v1/user',base),{redirect:'error',signal:AbortSignal.timeout(10000),headers:{Authorization:auth,apikey:env.SUPABASE_PUBLIC_KEY}});
    if(!res.ok){await res.body?.cancel();return json(res.status===401||res.status===403?401:503,{error:'Account session unavailable'});}
    const user=JSON.parse(await boundedText(res,64000));
    if(typeof user.id!=='string'||! /^[0-9a-f-]{36}$/i.test(user.id)||user.is_anonymous===true)return json(401,{error:'Invalid account session'});
    return json(200,{id:user.id});
  }catch{return json(503,{error:'Account session unavailable'});}
}
async function betaRPC(name,token,env,fetcher){
  const hash=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(token))),b=>b.toString(16).padStart(2,'0')).join('');
  const url=new URL('/rest/v1/rpc/'+name,env.SUPABASE_URL);
  const key=env.SUPABASE_SERVER_KEY;
  const auth=key.startsWith('eyJ')?{Authorization:'Bearer '+key}:{};
  const res=await fetcher(url,{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),headers:{...auth,apikey:key,'Content-Type':'application/json'},body:JSON.stringify({p_digest:hash})});
  if(!res.ok){await res.body?.cancel();throw new GatewayError(503,'Beta access temporarily unavailable');}
  return JSON.parse(await boundedText(res,1000));
}
async function reserveInvite(token,env,fetcher){
  const result=await betaRPC('sway_reserve_beta_try_on',token,env,fetcher);
  if(result==='unauthorized')throw new GatewayError(401,'SWAY session is not authorized');
  if(result==='paused')throw new GatewayError(503,'Beta try-on is temporarily paused. Please try again later.');
  if(result==='limit')throw new GatewayError(429,'Try-on allowance reached. Please try again later.');
  if(result!=='ok')throw new GatewayError(503,'Beta access temporarily unavailable');
}
function guestEnrollmentConfigured(env){
  return env.SWAY_GUEST_ENROLL_ENABLED==='true'&&env.SWAY_PROVIDER==='hf-dedicated'&&configured(env)
    &&typeof env.CATALOG_CLIENT_LIMIT?.limit==='function'&&typeof env.CATALOG_EDGE_LIMIT?.limit==='function';
}
function guestCatalogTryOnConfigured(env){
  return guestEnrollmentConfigured(env)&&guestCatalogConfigured(env)&&env.SWAY_GUEST_CATALOG_TRY_ON_ENABLED==='true'
    &&env.SWAY_BETA_CATALOG_TRY_ON_ENABLED==='true';
}
async function enrollGuest(request,env,fetcher){
  if(!guestEnrollmentConfigured(env))
      return json(503,{error:'Try-on beta is not open yet.'});
  const auth=request.headers.get('Authorization')||'';
  if(auth.length!==71||!/^Bearer [a-f0-9]{64}$/.test(auth))return json(401,{error:'Invalid SWAY session'});
  if(request.body!==null)return json(400,{error:'Session request must not include data'});
  const ip=request.headers.get('CF-Connecting-IP');
  if(!ip||ip.length>64)return json(503,{error:'Session temporarily unavailable'});
  try {
    const client=await env.CATALOG_CLIENT_LIMIT.limit({key:'beta-enroll:'+ip});
    const edge=await env.CATALOG_EDGE_LIMIT.limit({key:'beta-enroll'});
    if(!client.success||!edge.success)return json(429,{error:'Session setup busy. Try again later.'});
    const result=await betaRPC('sway_enroll_guest',auth.slice(7),env,fetcher);
    if(result==='ok')return json(200,{status:'ready'});
    if(result==='closed'||result==='paused')return json(503,{error:'Try-on beta is not open yet.'});
    if(result==='limit')return json(429,{error:'Beta enrollment is full.'});
    if(result==='unauthorized')return json(401,{error:'This SWAY session is no longer authorized.'});
    return json(503,{error:'Session temporarily unavailable'});
  }catch{return json(503,{error:'Session temporarily unavailable'});}
}
async function dedicatedPreview(person,garment,category,photoType,env,fetcher){
  const form=new FormData();form.append('person',person,'person.jpg');form.append('garment',garment,'garment.jpg');
  form.set('category',category);form.set('photo_type',photoType);form.set('sample_consent','true');
  const auth={Authorization:'Bearer '+env.HF_TOKEN,'X-Sway-Key':env.HF_DEDICATED_KEY};
  const image=await fetcher(env.HF_DEDICATED_URL,{method:'POST',redirect:'error',signal:AbortSignal.timeout(180000),headers:auth,body:form});
  if(!image.ok){await image.body?.cancel();throw new GatewayError(image.status===429?429:502,'Cloud GPU unavailable. Please try again later.');}
  return imageResponse(image);
}
export function createWorker(fetcher=fetch){const catalog=createCatalog(fetcher,guestCatalogTryOnConfigured);return {async fetch(request,env){
  const path=new URL(request.url).pathname;
  if(request.method==='GET'&&path==='/dev/discover')return catalogPreview();
  // Public, static capability metadata only. UCP requires public max-age >= 60.
  // Keep the default no-store policy for every other response, including listings and photos.
  if((request.method==='GET'||request.method==='HEAD')&&path==='/.well-known/ucp'){
    return new Response(request.method==='HEAD'?null:JSON.stringify(profile),{status:200,headers:{...headers,'Cache-Control':'public, max-age=300','Content-Type':'application/json'}});
  }
  if(request.method==='GET'&&path==='/v1/catalog/lookup'){
    if(env.SWAY_COLLECTION_ENABLED!=='true')return json(503,{error:'Cloud collection unavailable'});
    const verified=await accountSession(request,env,fetcher);
    if(!verified.ok)return verified;
    return catalog(request,env,json,matches);
  }
  if(request.method==='GET'&&(path==='/v1/catalog/search'||path==='/v1/discover'))return catalog(request,env,json,matches);
  if(request.method==='GET'&&(path==='/'||path==='/health'))return json(200,{status:'ok',service:'sway-cloud-dev',try_on:configured(env),catalog:catalogConfigured(env),guest_catalog:guestCatalogConfigured(env),provider:env.SWAY_PROVIDER||'huggingface'});
  if(request.method==='POST'&&path==='/v1/account/email/start')return accountEmail(request,env,fetcher,false);
  if(request.method==='POST'&&path==='/v1/account/email/verify')return accountEmail(request,env,fetcher,true);
  if(request.method==='POST'&&path==='/v1/account/google')return accountSocial(request,env,fetcher,'google');
  if(request.method==='POST'&&path==='/v1/account/delete')return accountDelete(request,env,fetcher);
  if(request.method==='POST'&&path==='/v1/account/apple')return accountSocial(request,env,fetcher,'apple');
  if(request.method==='POST'&&path==='/v1/account/refresh')return accountLifecycle(request,env,fetcher,false);
  if(request.method==='POST'&&path==='/v1/account/logout')return accountLifecycle(request,env,fetcher,true);
  if(path==='/v1/account/collection'&&request.method==='GET')return accountCollection(request,env,fetcher);
  if(path==='/v1/account/collection/item'&&['GET','PUT'].includes(request.method))return accountCollection(request,env,fetcher);
  if(path==='/v1/account/preferences'&&['GET','PUT'].includes(request.method))return accountPreferences(request,env,fetcher);
  if(path==='/v1/account/session'&&request.method==='GET')return accountSession(request,env,fetcher);
  if(path==='/v1/beta/session'&&request.method==='POST')return enrollGuest(request,env,fetcher);
  const guestCatalogRender=path==='/v1/beta/catalog-try-on';
  if((path!=='/v1/try-on'&&!guestCatalogRender)||request.method!=='POST')return json(404,{error:'Not found'});
  if(guestCatalogRender&&!guestCatalogTryOnConfigured(env))return json(503,{error:'Retailer try-on beta is not open yet.'});
  if(!configured(env))return json(503,{error:'Sample-only try-on is not configured'});
  const auth=request.headers.get('authorization')||'';
  const useInvite=env.SWAY_PROVIDER==='hf-dedicated';
  if(auth.length>512|| (useInvite ? !/^Bearer [a-f0-9]{64}$/.test(auth) : !await matches(auth,'Bearer '+env.SWAY_DEV_TOKEN)))return json(401,{error:'Unauthorized'});
  const len=Number(request.headers.get('content-length'));
  if(!Number.isInteger(len)||len<=0||len>MAX_BODY)return json(413,{error:'Request too large or missing length'});
  if(!request.headers.get('content-type')?.startsWith('multipart/form-data;'))return json(415,{error:'Expected multipart images'});
  try {
    // Enforce the actual body limit too; the caller-provided length is not a security boundary.
    const reader=request.body.getReader();let count=0;const parts=[];
    try {for(;;){const {done,value}=await reader.read();if(done)break;count+=value.byteLength;if(count>MAX_BODY)throw new GatewayError(413,'Request too large');parts.push(value);}}
    finally{await reader.cancel().catch(()=>{});}
    const form=await new Response(new Blob(parts),{headers:{'content-type':request.headers.get('content-type')}}).formData();
    const person=form.get('person');let garment=form.get('garment'),category=form.get('category'),type=form.get('photo_type');
    const catalogId=form.get('catalog_item');
    if(guestCatalogRender&&catalogId===null)return json(400,{error:'Approved garment required'});
    if(form.get('sample_consent')!=='true')return json(400,{error:'Sample-image consent required'});
    if(catalogId!==null){
      if(typeof catalogId!=='string'||form.has('garment')||form.has('category')||form.has('photo_type')||form.getAll('catalog_item').length!==1)return json(400,{error:'Invalid catalog try-on request'});
      const entry=approvedGarments(env).find(e=>e.id===catalogId);
      if(!entry)return json(403,{error:'This garment is not approved for try-on'});
      if(!await validPhoto(person))return json(400,{error:'Use a JPEG sample up to 2 MB'});
      // Reserve a beta attempt before fetching any retailer image or invoking the GPU.
      if(useInvite)await reserveInvite(auth.slice(7),env,fetcher);
      garment=await fetchApprovedGarment(entry,fetcher);category=entry.category;type=entry.photo_type;
    }
    if(!['tops','bottoms','one-pieces'].includes(category)||!['flat-lay','model'].includes(type))return json(400,{error:'Select a garment category and photo type'});
    if(!await validPhoto(person)||!await validPhoto(garment))return json(400,{error:'Use JPEG photos up to 2 MB each'});
    if(useInvite){if(catalogId===null)await reserveInvite(auth.slice(7),env,fetcher);return await dedicatedPreview(person,garment,category,type,env,fetcher);}
    return await gradio(person,garment,category,type,env,fetcher);
  }catch(e){return json(e instanceof GatewayError?e.status:502,{error:e instanceof GatewayError?e.message:'Try-on unavailable. Please try later.'});}
}};}
export default createWorker();





