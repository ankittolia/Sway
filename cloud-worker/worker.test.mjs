import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createWorker} from './worker.mjs';
const token='x'.repeat(40), env={SWAY_SAMPLE_ONLY:'true',HF_TOKEN:'hf_test',SWAY_DEV_TOKEN:token};
const jpeg=new File([new Uint8Array([255,216,255,217])],'a.jpg',{type:'image/jpeg'});
async function request({consent='true',auth=token,category='tops',image=jpeg}={}){
  const form=new FormData();form.set('person',image);form.set('garment',jpeg);form.set('sample_consent',consent);form.set('category',category);form.set('photo_type','flat-lay');
  const draft=new Request('https://sway.test/v1/try-on',{method:'POST',body:form});const body=await draft.arrayBuffer();
  return new Request(draft.url,{method:'POST',headers:{'Content-Type':draft.headers.get('Content-Type'),'content-length':String(body.byteLength),authorization:'Bearer '+auth},body});
}
const noCalls=()=>{throw new Error('Unexpected network call');};
test('health and disabled default',async()=>{const w=createWorker(noCalls);assert.equal((await (await w.fetch(new Request('https://sway.test/health'),{})).json()).try_on,false);assert.equal((await w.fetch(await request(),{})).status,503);});
test('wrong token, no consent, bad category, bad image rejected',async()=>{const w=createWorker(noCalls);for(const [input,status] of [[{auth:'wrong'},401],[{consent:'false'},400],[{category:'hats'},400],[{image:new File(['not jpeg'],'bad.jpg',{type:'image/jpeg'})},400]])assert.equal((await w.fetch(await request(input),env)).status,status);});
function provider({resultUrl='https://fashn-ai-fashn-vton-1-5.hf.space/gradio_api/file=/tmp/result.webp',failure=false}={}){let step=0;return async(url,init)=>{assert.equal(init.headers.Authorization,'Bearer hf_test');step++;if(step===1){assert.match(String(url),/\/upload$/);assert.equal(init.body.getAll('files').length,2);return Response.json(['/tmp/person.jpg','/tmp/garment.jpg']);}if(step===2){assert.match(String(url),/\/call\/try_on$/);const data=JSON.parse(init.body).data;assert.deepEqual(data.slice(2),['tops','flat-lay',50,1.5,42,true]);return failure?new Response('',{status:429}):Response.json({event_id:'test123'});}if(step===3)return new Response('event: heartbeat\ndata: null\n\nevent: complete\ndata: '+JSON.stringify([{url:resultUrl}])+'\n\n');assert.equal(step,4);return new Response(new Uint8Array([1,2,3]),{headers:{'Content-Type':'image/webp'}});};}
test('mocked upload, generation and image streaming',async()=>{const response=await createWorker(provider()).fetch(await request(),env);assert.equal(response.status,200);assert.equal(response.headers.get('Cache-Control'),'no-store');assert.deepEqual(new Uint8Array(await response.arrayBuffer()),new Uint8Array([1,2,3]));});
test('reject external result URL and map quota error',async()=>{assert.equal((await createWorker(provider({resultUrl:'https://evil.test/file'})).fetch(await request(),env)).status,502);assert.equal((await createWorker(provider({failure:true})).fetch(await request(),env)).status,429);});
const invite='a'.repeat(64);
const hfEnv={SWAY_SAMPLE_ONLY:'true',SWAY_BETA_ENABLED:'true',SUPABASE_URL:'https://sway-test.supabase.co',SUPABASE_SERVER_KEY:'sb_secret_test',SWAY_PROVIDER:'hf-dedicated',HF_DEDICATED_URL:'https://sway-owned.hf.space/render',HF_TOKEN:'hf_server_only',HF_DEDICATED_KEY:'s'.repeat(64)};
test('Dedicated HF requires beta, a trusted host, and server-only secret',async()=>{
  const w=createWorker(noCalls);
  for(const override of [{SWAY_BETA_ENABLED:'false'},{HF_DEDICATED_URL:'https://evil.test/render'},{HF_DEDICATED_KEY:'short'},{HF_TOKEN:''}])
    assert.equal((await w.fetch(await request({auth:invite}),{...hfEnv,...override})).status,503);
  assert.equal((await w.fetch(await request({auth:token}),hfEnv)).status,401);
});
test('Dedicated HF reserves invite and sends no tester token to model',async()=>{
  let calls=0;
  const response=await createWorker(async(url,init)=>{
    if(++calls===1){
      assert.equal(String(url),'https://sway-test.supabase.co/rest/v1/rpc/sway_reserve_beta_try_on');
      assert.equal(init.headers.apikey,'sb_secret_test');
      const digest=JSON.parse(init.body).p_digest;
      assert.match(digest,/^[a-f0-9]{64}$/);
      assert.equal(digest,Buffer.from(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(invite))).toString('hex'));
      return Response.json('ok');
    }
    assert.equal(String(url),hfEnv.HF_DEDICATED_URL);
    assert.equal(init.headers.Authorization,'Bearer hf_server_only');
    assert.equal(init.headers['X-Sway-Key'],hfEnv.HF_DEDICATED_KEY);
    assert.equal(init.body.get('sample_consent'),'true');
    return new Response(new Uint8Array([1,2,3]),{headers:{'Content-Type':'image/png'}});
  }).fetch(await request({auth:invite}),hfEnv);
  assert.equal(response.status,200);assert.equal(calls,2);
  assert.equal(response.headers.get('Cache-Control'),'no-store');
  assert.deepEqual(new Uint8Array(await response.arrayBuffer()),new Uint8Array([1,2,3]));
});
test('Dedicated HF quota rejection never calls model or fallback',async()=>{
  let calls=0;
  const response=await createWorker(async()=>{calls++;return Response.json('limit');}).fetch(await request({auth:invite}),hfEnv);
  assert.equal(response.status,429);assert.equal(calls,1);
});
test('Dedicated HF upstream failure never falls back',async()=>{
  let calls=0;
  const response=await createWorker(async()=>{if(++calls===1)return Response.json('ok');return new Response('',{status:503});}).fetch(await request({auth:invite}),hfEnv);
  assert.equal(response.status,502);assert.equal(calls,2);
});

test('Unknown provider and removed provider fail closed, with no upstream calls',async()=>{
  let calls=0;const w=createWorker(()=>{calls++;throw new Error('unexpected network');});
  for(const name of ['modal','unknown']){
    const config={...hfEnv,SWAY_PROVIDER:name};
    assert.equal((await (await w.fetch(new Request('https://sway.test/health'),config)).json()).try_on,false);
    assert.equal((await w.fetch(await request({auth:invite}),config)).status,503);
  }
  assert.equal(calls,0);
});
test('Dedicated HF invalid or unavailable quota never reaches GPU',async()=>{
  for(const [decision,status] of [['unauthorized',401],['unexpected',503],[null,503]]){
    let calls=0;
    const res=await createWorker(async()=>{calls++;return decision===null?new Response('',{status:500}):Response.json(decision);}).fetch(await request({auth:invite}),hfEnv);
    assert.equal(res.status,status);assert.equal(calls,1);
  }
});
test('Dedicated GPU busy response cannot fall back',async()=>{
  let calls=0;
  const res=await createWorker(async()=>{if(++calls===1)return Response.json('ok');return new Response('',{status:429});}).fetch(await request({auth:invite}),hfEnv);
  assert.equal(res.status,429);assert.equal(calls,2);
});

test('Remote beta pause rejects a valid invite without sending images to GPU',async()=>{
  let calls=0;
  const res=await createWorker(async(url)=>{
    calls++;assert.match(String(url),/sway_reserve_beta_try_on$/);return Response.json('paused');
  }).fetch(await request({auth:invite}),hfEnv);
  assert.equal(res.status,503);assert.equal(calls,1);
  assert.match((await res.json()).error,/temporarily paused/);
});
test('Remote pause and re-enable take effect without rebuilding the Worker',async()=>{
  let decision='paused', gpuCalls=0;
  const w=createWorker(async(url)=>{
    if(String(url).endsWith('sway_reserve_beta_try_on'))return Response.json(decision);
    gpuCalls++;return new Response(new Uint8Array([1,2,3]),{headers:{'Content-Type':'image/png'}});
  });
  assert.equal((await w.fetch(await request({auth:invite}),hfEnv)).status,503);
  assert.equal(gpuCalls,0);
  decision='ok';
  assert.equal((await w.fetch(await request({auth:invite}),hfEnv)).status,200);
  assert.equal(gpuCalls,1);
  decision='limit';
  assert.equal((await w.fetch(await request({auth:invite}),hfEnv)).status,429);
  assert.equal(gpuCalls,1);
});


const approvedEntry={id:'jacket-pilot',product_id:'p1',variant_id:'v1',seller_domain:'merchant.example',image_url:'https://cdn.shopify.com/s/files/1/2/jacket.jpg?v=1',category:'tops',photo_type:'flat-lay',permission_ref:'test-license-only',expires_at:'2099-01-01T00:00:00Z'};
const pilotEnv={...env,SWAY_CATALOG_ENABLED:'true',SWAY_APPROVED_GARMENTS:JSON.stringify([approvedEntry])};
async function catalogRequest({id='jacket-pilot',auth=token,consent='true',extra={},path='/v1/try-on'}={}){
  const form=new FormData();form.set('person',jpeg);form.set('sample_consent',consent);form.set('catalog_item',id);
  for(const [key,value] of Object.entries(extra))form.set(key,value);
  const draft=new Request('https://sway.test'+path,{method:'POST',body:form});const body=await draft.arrayBuffer();
  return new Request(draft.url,{method:'POST',headers:{'Content-Type':draft.headers.get('Content-Type'),'content-length':String(body.byteLength),authorization:'Bearer '+auth},body});
}
test('catalog try-on resolves exact approved JPEG server-side then invokes existing GPU provider',async()=>{
  const model=provider();let calls=0;
  const w=createWorker(async(url,init)=>{
    calls++;if(calls===1){assert.equal(url,approvedEntry.image_url);assert.equal(init.redirect,'error');assert.equal(init.headers.Authorization,undefined);return new Response(await jpeg.arrayBuffer(),{headers:{'Content-Type':'image/jpeg'}});}
    return model(url,init);
  });
  const res=await w.fetch(await catalogRequest(),pilotEnv);
  assert.equal(res.status,200);assert.equal(calls,5);
});
test('catalog requests fail closed for unapproved, expired, arbitrary host, invalid consent and disabled configuration',async()=>{
  let calls=0;const w=createWorker(()=>{calls++;return noCalls();});
  for(const [options,settings,status] of [
    [{id:'https://evil.test/a.jpg'},pilotEnv,403],
    [{},env,403],
    [{}, {...pilotEnv,SWAY_APPROVED_GARMENTS:JSON.stringify([{...approvedEntry,expires_at:'2000-01-01'}])},403],
    [{}, {...pilotEnv,SWAY_APPROVED_GARMENTS:JSON.stringify([{...approvedEntry,image_url:'https://cdn.shopify.com.evil.test/s/files/a.jpg'}])},403],
    [{}, {...pilotEnv,SWAY_APPROVED_GARMENTS:JSON.stringify([{...approvedEntry,permission_ref:''}])},403],
    [{consent:'false'},pilotEnv,400],
    [{auth:'wrong'},pilotEnv,401],
    [{extra:{garment:jpeg}},pilotEnv,400],
    [{extra:{category:'bottoms'}},pilotEnv,400],
  ])assert.equal((await w.fetch(await catalogRequest(options),settings)).status,status);
  assert.equal(calls,0);
});
test('non-JPEG, oversized and failed garment fetch never reach GPU',async()=>{
  for(const response of [
    new Response('not a jpeg',{headers:{'Content-Type':'image/jpeg'}}),
    new Response('png',{headers:{'Content-Type':'image/png'}}),
    new Response(new Uint8Array(2000001),{headers:{'Content-Type':'image/jpeg'}}),
    new Response('',{status:302,headers:{Location:'https://evil.test/file'}}),
  ]){
    let calls=0;const res=await createWorker(async()=>{calls++;return response;}).fetch(await catalogRequest(),pilotEnv);
    assert.equal(res.status,502);assert.equal(calls,1);
  }
});

const dedicatedCatalogEnv={...hfEnv,SWAY_CATALOG_ENABLED:'true',SWAY_BETA_CATALOG_TRY_ON_ENABLED:'true',SWAY_APPROVED_GARMENTS:JSON.stringify([approvedEntry])};
test('dedicated catalog pilot requires explicit opt-in and current permission',async()=>{
  const w=createWorker(noCalls);
  for(const override of [
    {SWAY_BETA_CATALOG_TRY_ON_ENABLED:'false'},
    {SWAY_APPROVED_GARMENTS:'[]'},
    {SWAY_APPROVED_GARMENTS:JSON.stringify([{...approvedEntry,expires_at:'2000-01-01'}])}
  ])assert.equal((await w.fetch(await catalogRequest({auth:invite}),{...dedicatedCatalogEnv,...override})).status,403);
  assert.equal((await w.fetch(await catalogRequest({auth:token}),dedicatedCatalogEnv)).status,401);
  assert.equal((await w.fetch(await catalogRequest({auth:invite,consent:'false'}),dedicatedCatalogEnv)).status,400);
  assert.equal((await w.fetch(await catalogRequest({auth:invite,extra:{garment:jpeg}}),dedicatedCatalogEnv)).status,400);
});
test('dedicated approved catalog rendering reserves quota exactly once before image fetch',async()=>{
  const calls=[];
  const w=createWorker(async(url,init)=>{
    calls.push(String(url));
    if(calls.length===1){assert.match(String(url),/sway_reserve_beta_try_on$/);return Response.json('ok');}
    if(calls.length===2){
      assert.equal(url,approvedEntry.image_url);
      assert.equal(init.headers.Authorization,undefined);
      assert.equal(init.redirect,'error');
      return new Response(await jpeg.arrayBuffer(),{headers:{'Content-Type':'image/jpeg'}});
    }
    assert.equal(url,hfEnv.HF_DEDICATED_URL);
    assert.equal(init.headers.Authorization,'Bearer hf_server_only');
    assert.equal(init.body.get('category'),'tops');
    assert.equal(init.body.get('photo_type'),'flat-lay');
    assert.equal(init.body.get('sample_consent'),'true');
    return new Response(new Uint8Array([1,2,3]),{headers:{'Content-Type':'image/png'}});
  });
  const res=await w.fetch(await catalogRequest({auth:invite}),dedicatedCatalogEnv);
  assert.equal(res.status,200);assert.equal(calls.length,3);
  assert.equal(res.headers.get('Cache-Control'),'no-store');
});
test('dedicated catalog quota rejection never fetches garment or invokes GPU',async()=>{
  for(const [decision,status] of [['limit',429],['paused',503],['unauthorized',401]]){
    let calls=0;
    const w=createWorker(async(url)=>{calls++;assert.match(String(url),/sway_reserve_beta_try_on$/);return Response.json(decision);});
    assert.equal((await w.fetch(await catalogRequest({auth:invite}),dedicatedCatalogEnv)).status,status);
    assert.equal(calls,1);
  }
});

const allowGuest = {limit:async()=>({success:true})};
const guestEnv={...hfEnv,SWAY_GUEST_ENROLL_ENABLED:'true',CATALOG_CLIENT_LIMIT:allowGuest,CATALOG_EDGE_LIMIT:allowGuest};
function enrollRequest(auth=invite,ip='203.0.113.1',body=undefined){
  return new Request('https://sway.test/v1/beta/session',{method:'POST',headers:{authorization:'Bearer '+auth,...(ip?{'CF-Connecting-IP':ip}:{})},body});
}
test('guest enrollment fails closed before RPC for invalid config, auth, IP or body',async()=>{
  const w=createWorker(noCalls);
  for(const config of [hfEnv,{...guestEnv,SWAY_PROVIDER:'huggingface'},{...guestEnv,CATALOG_EDGE_LIMIT:null}])
    assert.equal((await w.fetch(enrollRequest(),config)).status,503);
  assert.equal((await w.fetch(enrollRequest('bad'),guestEnv)).status,401);
  assert.equal((await w.fetch(enrollRequest(invite,''),guestEnv)).status,503);
  assert.equal((await w.fetch(enrollRequest(invite,'203.0.113.1','no'),guestEnv)).status,400);
  assert.equal((await w.fetch(enrollRequest(),{...guestEnv,CATALOG_CLIENT_LIMIT:{limit:async()=>({success:false})}})).status,429);
});
test('guest enrollment sends only a digest to private RPC, never calls GPU',async()=>{
  for(const [result,status] of [['ok',200],['limit',429],['closed',503],['unauthorized',401],['unexpected',503]]){
    let calls=0;
    const w=createWorker(async(url,init)=>{
      calls++;
      assert.equal(String(url),'https://sway-test.supabase.co/rest/v1/rpc/sway_enroll_guest');
      assert.equal(init.headers.apikey,'sb_secret_test');
      assert.deepEqual(JSON.parse(init.body),{p_digest:Buffer.from(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(invite))).toString('hex')});
      return Response.json(result);
    });
    const r=await w.fetch(enrollRequest(),guestEnv);
    assert.equal(r.status,status);assert.equal(calls,1);assert.equal(r.headers.get('Cache-Control'),'no-store');
  }
});


test('guest retailer render is gated, consented, quota-protected and cannot use loose images',async()=>{
  const path='/v1/beta/catalog-try-on';
  const env={...dedicatedCatalogEnv,...guestEnv,SWAY_PUBLIC_CATALOG_ENABLED:'true',SHOPIFY_CLIENT_ID:'test',SHOPIFY_CLIENT_SECRET:'test',SWAY_DEV_TOKEN:token,SWAY_GUEST_CATALOG_TRY_ON_ENABLED:'true'};
  const w=createWorker(noCalls);
  for(const override of [{SWAY_GUEST_CATALOG_TRY_ON_ENABLED:'false'},{SWAY_GUEST_ENROLL_ENABLED:'false'},{SWAY_PROVIDER:'huggingface'},{SWAY_BETA_CATALOG_TRY_ON_ENABLED:'false'}]){
    assert.equal((await w.fetch(await catalogRequest({path,auth:invite}),{...env,...override})).status,503);
  }
  for(const [input,status] of [[{auth:token},401],[{consent:'false'},400],[{id:'unknown'},403],[{extra:{garment:jpeg}},400],[{extra:{category:'tops'}},400]]){
    assert.equal((await w.fetch(await catalogRequest({path,auth:invite,...input}),env)).status,status);
  }
  const loose=await request({auth:invite});assert.equal((await w.fetch(new Request('https://sway.test'+path,{method:'POST',headers:loose.headers,body:await loose.arrayBuffer()}),env)).status,400);
  const calls=[];
  const render=createWorker(async(url,init)=>{
    calls.push(String(url));
    if(calls.length===1){assert.match(String(url),/sway_reserve_beta_try_on$/);return Response.json('ok');}
    if(calls.length===2){assert.equal(url,approvedEntry.image_url);assert.equal(init.headers.Authorization,undefined);return new Response(await jpeg.arrayBuffer(),{headers:{'Content-Type':'image/jpeg'}});}
    assert.equal(url,hfEnv.HF_DEDICATED_URL);assert.equal(init.body.get('category'),'tops');
    return new Response(new Uint8Array([1,2,3]),{headers:{'Content-Type':'image/png'}});
  });
  assert.equal((await render.fetch(await catalogRequest({path,auth:invite}),env)).status,200);assert.equal(calls.length,3);
  for(const decision of ['unauthorized','paused','limit']){
    const denied=[];const worker=createWorker(async(url)=>{denied.push(String(url));return Response.json(decision)});
    assert.equal((await worker.fetch(await catalogRequest({path,auth:invite}),env)).status,({unauthorized:401,paused:503,limit:429})[decision]);assert.equal(denied.length,1);assert.match(denied[0],/sway_reserve_beta_try_on$/);
  }
});

const accountEnv={SWAY_ACCOUNTS_ENABLED:'true',SUPABASE_URL:'https://sway-test.supabase.co',SUPABASE_PUBLIC_KEY:'public_test',CATALOG_CLIENT_LIMIT:{limit:async()=>({success:true})},CATALOG_EDGE_LIMIT:{limit:async()=>({success:true})}};
function accountRequest(path,body,auth){
  const headers={'CF-Connecting-IP':'203.0.113.1'};
  if(body!==undefined)headers['Content-Type']='application/json';
  if(auth)headers.Authorization=auth;
  return new Request('https://sway.test/v1/account/'+path,{method:path==='session'?'GET':'POST',headers,body:body===undefined?undefined:JSON.stringify(body)});
}
test('account endpoints disabled by default without upstream calls',async()=>{
  for(const [path,body] of [['email/start',{email:'a@example.com'}],['email/verify',{email:'a@example.com',code:'123456'}],['refresh',{refresh_token:'old'}],['logout'],['session']]){
    const r=await createWorker(noCalls).fetch(accountRequest(path,body,'Bearer a.b.c'),{...accountEnv,SWAY_ACCOUNTS_ENABLED:'false'});
    assert.equal(r.status,503);assert.equal(r.headers.get('Cache-Control'),'no-store');
  }
});
test('account invalid input and rate limits never reach provider',async()=>{
  let calls=0;const w=createWorker(async()=>{calls++;throw Error('unexpected upstream')});
  for(const [path,body,auth,status] of [['email/start',{email:'bad'},null,400],['email/verify',{email:'a@example.com',code:'bad'},null,400],['refresh',{refresh_token:'bad token'},null,400],['logout',undefined,'Bearer bad',401],['logout',{},'Bearer a.b.c',400],['session',undefined,'Bearer bad',401]]){
    assert.equal((await w.fetch(accountRequest(path,body,auth),accountEnv)).status,status);
  }
  assert.equal((await w.fetch(accountRequest('refresh',{refresh_token:'old'}),{...accountEnv,CATALOG_EDGE_LIMIT:{limit:async()=>({success:false})}})).status,429);
  assert.equal(calls,0);
});
test('email OTP and verification forward only expected fields',async()=>{
  for(const verify of [false,true]){
    let calls=0;
    const w=createWorker(async(url,init)=>{
      calls++;assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/'+(verify?'verify':'otp'));
      assert.equal(init.headers.apikey,'public_test');assert.equal(init.redirect,'error');
      assert.deepEqual(JSON.parse(init.body),verify?{email:'a@example.com',token:'123456',type:'email'}:{email:'a@example.com',create_user:true});
      return Response.json({access_token:'a.b.c',refresh_token:'rotated',expires_in:3600,private_field:'omit'});
    });
    const r=await w.fetch(accountRequest('email/'+(verify?'verify':'start'),{email:'a@example.com',code:'123456',extra:'omit'}),accountEnv);
    assert.equal(r.status,200);assert.equal(calls,1);assert.equal(r.headers.get('Cache-Control'),'no-store');
    assert.deepEqual(await r.json(),verify?{access_token:'a.b.c',refresh_token:'rotated',expires_in:3600}:{status:'sent'});
  }
});
test('refresh rotates credentials and distinguishes transient from invalid session',async()=>{
  for(const [upstream,status] of [[200,200],[400,401],[401,401],[429,429],[503,503]]){
    const w=createWorker(async(url,init)=>{
      assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/token?grant_type=refresh_token');
      assert.deepEqual(JSON.parse(init.body),{refresh_token:'old'});assert.equal(init.headers.Authorization,undefined);
      return Response.json({access_token:'a.b.c',refresh_token:'rotated',expires_in:3600,extra:'omit'},{status:upstream});
    });
    const r=await w.fetch(accountRequest('refresh',{refresh_token:'old'}),accountEnv);
    assert.equal(r.status,status);assert.equal(r.headers.get('Cache-Control'),'no-store');
    if(status===200)assert.deepEqual(await r.json(),{access_token:'a.b.c',refresh_token:'rotated',expires_in:3600});
  }
});
test('logout forwards bearer and no body; session excludes anonymous users',async()=>{
  const w=createWorker(async(url,init)=>{
    assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/logout?scope=local');
    assert.equal(init.headers.Authorization,'Bearer a.b.c');assert.equal(init.body,undefined);
    return new Response(null,{status:204});
  });
  const r=await w.fetch(accountRequest('logout',undefined,'Bearer a.b.c'),accountEnv);
  assert.equal(r.status,200);assert.deepEqual(await r.json(),{status:'signed_out'});
  const id='12345678-1234-1234-1234-123456789abc';
  for(const anonymous of [false,true]){
    const res=await createWorker(async(url,init)=>{
      assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/user');assert.equal(init.headers.Authorization,'Bearer a.b.c');
      return Response.json({id,is_anonymous:anonymous,email:'private@example.com'});
    }).fetch(accountRequest('session',undefined,'Bearer a.b.c'),accountEnv);
    assert.equal(res.status,anonymous?401:200);
    if(!anonymous)assert.deepEqual(await res.json(),{id});
  }
});

test('Google credential exchange is independently gated and delegates verification',async()=>{
  const input={id_token:'a.b.c',nonce:'n'.repeat(32)};
  const config={...accountEnv,SWAY_GOOGLE_SIGNIN_ENABLED:'true'};
  assert.equal((await createWorker(noCalls).fetch(accountRequest('google',input),accountEnv)).status,503);
  assert.equal((await createWorker(noCalls).fetch(accountRequest('google',{...input,nonce:'short'}),config)).status,400);
  assert.equal((await createWorker(noCalls).fetch(accountRequest('google',input),{...config,CATALOG_EDGE_LIMIT:{limit:async()=>({success:false})}})).status,429);
  for(const [upstream,status] of [[200,200],[400,401],[429,429],[503,503]]){
    const r=await createWorker(async(url,init)=>{
      assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/token?grant_type=id_token');
      assert.equal(init.redirect,'error');assert.equal(init.headers.apikey,'public_test');
      assert.deepEqual(JSON.parse(init.body),{provider:'google',...input});
      return Response.json({access_token:'a.b.c',refresh_token:'rotated',expires_in:3600,extra:'omit'},{status:upstream});
    }).fetch(accountRequest('google',{...input,provider:'apple'},undefined),config);
    assert.equal(r.status,status);assert.equal(r.headers.get('Cache-Control'),'no-store');
    if(status===200)assert.deepEqual(await r.json(),{access_token:'a.b.c',refresh_token:'rotated',expires_in:3600});
  }
});

test('Apple credential exchange is independently gated and delegates verification',async()=>{
  const input={id_token:'a.b.c',nonce:'n'.repeat(32)};
  const config={...accountEnv,SWAY_APPLE_SIGNIN_ENABLED:'true'};
  assert.equal((await createWorker(noCalls).fetch(accountRequest('apple',input),accountEnv)).status,503);
  assert.equal((await createWorker(noCalls).fetch(accountRequest('apple',{...input,nonce:'short'}),config)).status,400);
  assert.equal((await createWorker(noCalls).fetch(accountRequest('apple',input),{...config,CATALOG_EDGE_LIMIT:{limit:async()=>({success:false})}})).status,429);
  for(const [upstream,status] of [[200,200],[400,401],[429,429],[503,503]]){
    const r=await createWorker(async(url,init)=>{
      assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/token?grant_type=id_token');
      assert.equal(init.redirect,'error');assert.equal(init.headers.apikey,'public_test');
      assert.deepEqual(JSON.parse(init.body),{provider:'apple',...input});
      return Response.json({access_token:'a.b.c',refresh_token:'rotated',expires_in:3600,extra:'omit'},{status:upstream});
    }).fetch(accountRequest('apple',{...input,provider:'google'},undefined),config);
    assert.equal(r.status,status);assert.equal(r.headers.get('Cache-Control'),'no-store');
    if(status===200)assert.deepEqual(await r.json(),{access_token:'a.b.c',refresh_token:'rotated',expires_in:3600});
  }
});

test('Google and Apple flags cannot enable each other',async()=>{
  const input={id_token:'a.b.c',nonce:'n'.repeat(32)};
  for(const [route,flag] of [['apple','SWAY_GOOGLE_SIGNIN_ENABLED'],['google','SWAY_APPLE_SIGNIN_ENABLED']]){
    assert.equal((await createWorker(noCalls).fetch(accountRequest(route,input),{...accountEnv,[flag]:'true'})).status,503);
  }
});

test('account deletion is gated, requires confirmation and uses verified identity only',async()=>{
  const config={...accountEnv,SWAY_ACCOUNT_DELETION_ENABLED:'true',SUPABASE_SERVER_KEY:'server_test'};
  const bearer='Bearer a.'+Buffer.from(JSON.stringify({sub:'12345678-1234-1234-1234-123456789abc',session_id:'12345678-1234-1234-1234-123456789abd',amr:[{method:'otp',timestamp:Math.floor(Date.now()/1000)}]})).toString('base64url')+'.c';
  const request=(body)=>accountRequest('delete',body,bearer);
  assert.equal((await createWorker(noCalls).fetch(request({confirm:'DELETE'}),accountEnv)).status,503);
  assert.equal((await createWorker(noCalls).fetch(request({confirm:'DELETE',id:'other'}),config)).status,400);
  const id='12345678-1234-1234-1234-123456789abc';
  for(const provider of ['email','google','apple']){
    let calls=0;
    const r=await createWorker(async(url,init)=>{
      calls++;
      if(calls===1){
        assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/user');
        assert.equal(init.headers.Authorization,bearer);
        return Response.json({id,is_anonymous:false,identities:[{provider}],last_sign_in_at:new Date().toISOString()});
      }
      assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/admin/users/'+id);
      assert.equal(init.method,'DELETE');assert.equal(init.headers.apikey,'server_test');
      return new Response(null,{status:204});
    }).fetch(request({confirm:'DELETE'}),config);
    assert.equal(r.status,provider==='apple'?409:200);
    assert.equal(calls,provider==='apple'?1:2);
  }
});

test('deletion rejects missing, invalid, future or stale sign-in timestamps',async()=>{
  const config={...accountEnv,SWAY_ACCOUNT_DELETION_ENABLED:'true',SUPABASE_SERVER_KEY:'server_test'};
  for(const last_sign_in_at of [undefined,'invalid',new Date(Date.now()+60000).toISOString(),new Date(Date.now()-600000).toISOString()]){
    let calls=0;
    const r=await createWorker(async(url)=>{
      calls++;assert.equal(String(url),'https://sway-test.supabase.co/auth/v1/user');
      return Response.json({id:'12345678-1234-1234-1234-123456789abc',is_anonymous:false,identities:[{provider:'email'}],last_sign_in_at});
    }).fetch(accountRequest('delete',{confirm:'DELETE'},'Bearer a.b.c'),config);
    assert.equal(r.status,403);assert.equal(calls,1);
  }
});

test('deletion requires recent authentication claims for the verified user session',async()=>{
  const id='12345678-1234-1234-1234-123456789abc';
  const config={...accountEnv,SWAY_ACCOUNT_DELETION_ENABLED:'true',SUPABASE_SERVER_KEY:'server_test'};
  const now=Math.floor(Date.now()/1000);
  const valid={sub:id,session_id:'12345678-1234-1234-1234-123456789abd',amr:[{method:'otp',timestamp:now}]};
  for(const claims of [{...valid,sub:'other'},{...valid,session_id:undefined},{...valid,amr:[]},{...valid,amr:[{method:'otp',timestamp:now-600}]},{...valid,amr:[{method:'token_refresh',timestamp:now}]}]){
    let calls=0;
    const bearer='Bearer a.'+Buffer.from(JSON.stringify(claims)).toString('base64url')+'.c';
    const r=await createWorker(async()=>{
      calls++;return Response.json({id,is_anonymous:false,identities:[{provider:'email'}],last_sign_in_at:new Date().toISOString()});
    }).fetch(accountRequest('delete',{confirm:'DELETE'},bearer),config);
    assert.equal(r.status,403);assert.equal(calls,1);
  }
});

test('Apple revocation exchanges code and revokes refresh token without redirects',async()=>{
  const {revokeAppleAuthorization}=await import('./apple-revocation.mjs');
  let calls=0;
  await revokeAppleAuthorization({code:'test-code',clientId:'test-client',clientSecret:'test-secret',expectedSubject:'test-subject'},async(url,init)=>{
    calls++;assert.equal(init.redirect,'error');assert.equal(init.method,'POST');
    assert.equal(init.body.get('client_id'),'test-client');
    if(calls===1){
      assert.equal(url,'https://appleid.apple.com/auth/token');
      assert.equal(init.body.get('code'),'test-code');
      return Response.json({refresh_token:'test-refresh',id_token:'a.'+Buffer.from(JSON.stringify({iss:'https://appleid.apple.com',aud:'test-client',sub:'test-subject',exp:Math.floor(Date.now()/1000)+300})).toString('base64url')+'.c'});
    }
    assert.equal(url,'https://appleid.apple.com/auth/revoke');
    assert.equal(init.body.get('token'),'test-refresh');
    assert.equal(init.body.get('token_type_hint'),'refresh_token');
    return new Response(null,{status:200});
  });
  assert.equal(calls,2);
  await assert.rejects(revokeAppleAuthorization({code:'test-code',clientId:'test-client',clientSecret:'test-secret',expectedSubject:'test-subject'},async()=>new Response(null,{status:400})));
});

test('Apple revocation refuses mismatched subject, audience or expired identity',async()=>{
  const {revokeAppleAuthorization}=await import('./apple-revocation.mjs');
  const valid={iss:'https://appleid.apple.com',aud:'test-client',sub:'test-subject',exp:Math.floor(Date.now()/1000)+300};
  for(const claims of [{...valid,sub:'other'},{...valid,aud:'other'},{...valid,iss:'other'},{...valid,exp:0}]){
    let calls=0;
    await assert.rejects(revokeAppleAuthorization({code:'test-code',clientId:'test-client',clientSecret:'test-secret',expectedSubject:'test-subject'},async()=>{
      calls++;
      return Response.json({refresh_token:'test-refresh',id_token:'a.'+Buffer.from(JSON.stringify(claims)).toString('base64url')+'.c'});
    }));
    assert.equal(calls,1);
  }
});

test('deletion recovery RPC uses fixed server-only endpoint and validates state',async()=>{
  const {deletionRecovery}=await import('./deletion-recovery.mjs');
  const id='12345678-1234-1234-1234-123456789abc';
  const env={SUPABASE_URL:'https://sway-test.supabase.co',SUPABASE_SERVER_KEY:'server_test'};
  assert.equal(await deletionRecovery(id,'begin',env,async(url,init)=>{
    assert.equal(String(url),'https://sway-test.supabase.co/rest/v1/rpc/sway_deletion_recovery');
    assert.equal(init.redirect,'error');assert.equal(init.headers.apikey,'server_test');
    assert.deepEqual(JSON.parse(init.body),{p_user_id:id,p_action:'begin'});
    return Response.json('requested');
  }),'requested');
  await assert.rejects(deletionRecovery(id,'read',env,async()=>Response.json('unexpected')));
  await assert.rejects(deletionRecovery(id,'read',env,async()=>new Response(null,{status:503})));
  await assert.rejects(deletionRecovery(id,'read',env,async()=>Response.json('x'.repeat(2000))));
  await assert.rejects(deletionRecovery(id,'other',env,noCalls));
  await assert.rejects(deletionRecovery(id,'read',{...env,SUPABASE_URL:'https://example.com'},noCalls));
});

test('Apple deletion orchestration claims steps and fails closed on ambiguous revocation',async()=>{
  const {completeAppleDeletion}=await import('./apple-deletion.mjs');
  for(const fail of [false,true]){
    let state='missing',revocations=0,deletions=0;
    const recover=async(id,action)=>{
      if(action==='begin'&&state==='missing')state='requested';
      if(action==='claim_revoke'&&state==='requested'){state='revoking';return 'claimed';}
      if(action==='revoked'&&state==='revoking')state='revoked';
      if(action==='claim_delete'&&state==='revoked'){state='deleting';return 'claimed';}
      if(action==='finish'&&state==='deleting')state='missing';
      return state;
    };
    const deps={recover,revoke:async()=>{revocations++;if(fail)throw Error('ambiguous');},remove:async()=>{deletions++;}};
    const input={userId:'verified-id',expectedSubject:'verified-subject',code:'code'};
    assert.equal(await completeAppleDeletion(input,deps),fail?'assisted':'deleted');
    assert.equal(revocations,1);assert.equal(deletions,fail?0:1);
    if(fail){assert.equal(await completeAppleDeletion(input,deps),'assisted');assert.equal(revocations,1);}
  }
});

test('Apple deletion gateway remains assisted-only without independent enablement or verified subject',async()=>{
  const id='12345678-1234-1234-1234-123456789abc';
  const bearer='Bearer a.'+Buffer.from(JSON.stringify({sub:id,session_id:'12345678-1234-1234-1234-123456789abd',amr:[{method:'oauth',timestamp:Math.floor(Date.now()/1000)}]})).toString('base64url')+'.c';
  const config={...accountEnv,SWAY_ACCOUNT_DELETION_ENABLED:'true',SUPABASE_SERVER_KEY:'server_test',APPLE_CLIENT_ID:'client',APPLE_CLIENT_SECRET:'secret'};
  for(const enabled of ['false','true']){
    let calls=0;
    const r=await createWorker(async()=>{calls++;return Response.json({id,is_anonymous:false,last_sign_in_at:new Date().toISOString(),identities:[{provider:'apple'}]});}).fetch(accountRequest('delete',{confirm:'DELETE',apple_code:'code'},bearer),{...config,SWAY_APPLE_DELETION_ENABLED:enabled});
    assert.equal(r.status,409);assert.equal(calls,1);
  }
});

test('Apple deletion requests authorization only after verified identity and recovery state',async()=>{
  const id='12345678-1234-1234-1234-123456789abc';
  const bearer='Bearer a.'+Buffer.from(JSON.stringify({sub:id,session_id:'12345678-1234-1234-1234-123456789abd',amr:[{method:'oauth',timestamp:Math.floor(Date.now()/1000)}]})).toString('base64url')+'.c';
  const config={...accountEnv,SWAY_ACCOUNT_DELETION_ENABLED:'true',SWAY_APPLE_DELETION_ENABLED:'true',SUPABASE_SERVER_KEY:'server_test',APPLE_CLIENT_ID:'client',APPLE_CLIENT_SECRET:'secret'};
  let calls=0;
  const r=await createWorker(async(url,init)=>{
    calls++;
    if(calls===1)return Response.json({id,is_anonymous:false,last_sign_in_at:new Date().toISOString(),identities:[{provider:'apple',identity_data:{sub:'apple-subject'}}]});
    assert.equal(String(url),'https://sway-test.supabase.co/rest/v1/rpc/sway_deletion_recovery');
    assert.deepEqual(JSON.parse(init.body),{p_user_id:id,p_action:'begin'});
    return Response.json('requested');
  }).fetch(accountRequest('delete',{confirm:'DELETE'},bearer),config);
  assert.equal(r.status,403);assert.equal((await r.json()).code,'apple_authorization_required');assert.equal(calls,2);
});

test('cloud preferences are gated and use verified account identity',async()=>{
 const id='12345678-1234-1234-1234-123456789abc';
 const config={...accountEnv,SWAY_PREFERENCES_ENABLED:'true',SUPABASE_SERVER_KEY:'server_test'};
 const req=()=>new Request('https://worker.test/v1/account/preferences',{method:'PUT',headers:{Authorization:'Bearer a.b.c','Content-Type':'application/json','CF-Connecting-IP':'192.0.2.1'},body:JSON.stringify({audience:'All',revision:1})});
 assert.equal((await createWorker(noCalls).fetch(req(),accountEnv)).status,503);
 let calls=0;
 const r=await createWorker(async(url,init)=>{
  calls++;
  if(calls===1)return Response.json({id,is_anonymous:false});
  assert.equal(String(url),'https://sway-test.supabase.co/rest/v1/rpc/sway_write_shopping_preferences');
  assert.deepEqual(JSON.parse(init.body),{p_user_id:id,p_audience:'All',p_revision:1});
  return Response.json({conflict:true,audience:'Men',revision:2});
 }).fetch(req(),config);
 assert.equal(r.status,409);assert.deepEqual(await r.json(),{audience:'Men',revision:2});
});

test('cloud saved item rejects stale writes without overwriting another device',async()=>{
 const id='12345678-1234-1234-1234-123456789abc';
 const config={...accountEnv,SWAY_COLLECTION_ENABLED:'true',SUPABASE_SERVER_KEY:'server_test'};
 const req=()=>new Request('https://worker.test/v1/account/collection/item?item=product-1',{method:'PUT',headers:{Authorization:'Bearer a.b.c','Content-Type':'application/json','CF-Connecting-IP':'192.0.2.1'},body:JSON.stringify({saved:false,revision:1})});
 assert.equal((await createWorker(noCalls).fetch(req(),accountEnv)).status,503);
 let calls=0;
 const r=await createWorker(async(url,init)=>{
  if(++calls===1)return Response.json({id,is_anonymous:false});
  assert.equal(String(url),'https://sway-test.supabase.co/rest/v1/rpc/sway_write_saved_item');
  assert.deepEqual(JSON.parse(init.body),{p_user_id:id,p_item_id:'product-1',p_saved:false,p_revision:1});
  return Response.json({conflict:true,saved:true,revision:2});
 }).fetch(req(),config);
 assert.equal(r.status,409);assert.deepEqual(await r.json(),{saved:true,revision:2});
});

test('cloud collection pages active identifiers without a total collection cap',async()=>{
 const id='12345678-1234-1234-1234-123456789abc';
 const config={...accountEnv,SWAY_COLLECTION_ENABLED:'true',SUPABASE_SERVER_KEY:'server_test'};
 let calls=0;
 const req=new Request('https://worker.test/v1/account/collection?after=previous',{headers:{Authorization:'Bearer a.b.c','CF-Connecting-IP':'192.0.2.1'}});
 const response=await createWorker(async(url)=>{
  if(++calls===1)return Response.json({id,is_anonymous:false});
  const u=new URL(url);
  assert.equal(u.searchParams.get('user_id'),'eq.'+id);
  assert.equal(u.searchParams.get('saved'),'eq.true');
  assert.equal(u.searchParams.get('item_id'),'gt.previous');
  assert.equal(u.searchParams.get('limit'),'101');
  return Response.json(Array.from({length:101},(_,i)=>({item_id:'product-'+String(i).padStart(3,'0'),revision:1})));
 }).fetch(req,config);
 assert.equal(response.status,200);
 const result=await response.json();
 assert.equal(result.items.length,100);assert.equal(result.next_cursor,'product-099');
});
