import {test} from 'node:test';
import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
import {createWorker} from './worker.mjs';
const config={SWAY_CATALOG_ENABLED:'true',SWAY_DEV_TOKEN:'t'.repeat(40),SHOPIFY_CLIENT_ID:'test-id',SHOPIFY_CLIENT_SECRET:'test-secret'};
const req=(q='',auth=config.SWAY_DEV_TOKEN)=>new Request('https://sway.test/v1/catalog/search?'+q,{headers:{Authorization:'Bearer '+auth}});
const noCalls=()=>{throw new Error('Unexpected upstream request');};
const sample={jsonrpc:'2.0',id:1,result:{structuredContent:{ucp:{status:'success'},products:[{id:'p1',title:'Jacket',media:[{type:'image',url:'https://cdn.shopify.com/example.jpg'}],variants:[{id:'v1',seller:{name:'Test Merchant',domain:'merchant.example'},price:{amount:7900,currency:'USD'},url:'https://merchant.example/products/jacket?shcgid=abc&shclid=xyz',availability:{available:true},options:[{name:'Size',label:'M'}]}]}],pagination:{has_next_page:true,cursor:'opaque+/='}}}};
test('disabled or missing config and unauthorized access do not contact provider',async()=>{
  let calls=0;const w=createWorker(()=>{calls++;return noCalls();});
  for(const env of [{},{...config,SWAY_CATALOG_ENABLED:'false'},{...config,SHOPIFY_CLIENT_SECRET:''}])assert.equal((await w.fetch(req(),env)).status,503);
  assert.equal((await w.fetch(req('','wrong'),config)).status,401);
  assert.equal(calls,0);
});
test('public profile and health disclose no credentials',async()=>{
  const w=createWorker(noCalls);
  const profileResponse=await w.fetch(new Request('https://sway.test/.well-known/ucp'),config);
  assert.equal(profileResponse.status,200);
  assert.equal(profileResponse.headers.get('Content-Type'),'application/json');
  assert.equal(profileResponse.headers.get('Cache-Control'),'public, max-age=300');
  const profile=await profileResponse.json();
  const head=await w.fetch(new Request('https://sway.test/.well-known/ucp',{method:'HEAD'}),config);
  assert.equal(head.status,200);
  assert.equal(head.headers.get('Cache-Control'),profileResponse.headers.get('Cache-Control'));
  assert.equal(await head.text(),'');
  assert.equal(profile.ucp.version,'2026-08-25');
  assert.ok(profile.ucp.capabilities['dev.shopify.catalog.global']);
  const healthResponse=await w.fetch(new Request('https://sway.test/health'),config);
  assert.equal(healthResponse.headers.get('Cache-Control'),'no-store');
  const health=await healthResponse.text();
  assert.equal(JSON.parse(health).catalog,true);
  assert.ok(!health.includes(config.SHOPIFY_CLIENT_SECRET));
});
test('validation rejects invalid parameters without upstream calls',async()=>{
  let calls=0;const w=createWorker(()=>{calls++;return noCalls();});
  for(const query of ['category=unknown','shop=https://evil.test','max_price_cents=-1','limit=21','q=a&q=b','size=','cursor=','unexpected=1'])assert.equal((await w.fetch(req(query),config)).status,400,query);
  assert.equal(calls,0);
});
test('OAuth and UCP search with retailer, category, size, color, price and pagination',async()=>{
  let calls=0;
  const w=createWorker(async(url,init)=>{
    assert.equal(init.redirect,'error');assert.equal(init.headers['User-Agent'],'SWAY-Catalog/1.0');assert.equal(init.headers.Accept,'application/json');calls++;
    if(calls===1){
      assert.equal(url,'https://api.shopify.com/auth/access_token');
      assert.deepEqual(JSON.parse(init.body),{grant_type:'client_credentials',client_id:'test-id',client_secret:'test-secret'});
      return Response.json({access_token:'provider-token',expires_in:3600});
    }
    assert.equal(url,'https://catalog.shopify.com/api/ucp/mcp');
    assert.equal(init.headers.Authorization,'Bearer provider-token');
    const body=JSON.parse(init.body);assert.equal(body.params.name,'search_catalog');
    const {catalog,meta}=body.params.arguments;
    assert.match(meta['ucp-agent'].profile,/\/\.well-known\/ucp$/);
    assert.equal(catalog.query,'linen jackets');
    assert.deepEqual(catalog.filters,{ships_to:{country:'US'},available:true,shops:['merchant.example'],attributes:[{name:'Color',values:['Black']},{name:'Size',values:['M']}],price:{max:10000}});
    assert.deepEqual(catalog.pagination,{limit:12,cursor:'opaque+/='});
    return Response.json(sample);
  });
  const response=await w.fetch(req('q=linen&category=jackets&shop=merchant.example&size=M&color=Black&max_price_cents=10000&cursor=opaque%2B%2F%3D'),config);
  assert.equal(response.status,200);
  const result=await response.json();assert.equal(result.source,'shopify');assert.equal(result.try_on_allowed,false);assert.equal(result.next_cursor,'opaque+/=');
  assert.equal(result.products[0].offers[0].url,sample.result.structuredContent.products[0].variants[0].url);
  assert.equal(result.products[0].offers[0].price.amount,7900);
  assert.equal(response.headers.get('Cache-Control'),'no-store');
  assert.equal(calls,2);
});
test('empty successful results distinct from errors, unsafe URLs excluded',async()=>{
  const invalid=structuredClone(sample);invalid.result.structuredContent.products[0].variants[0].url='javascript:alert(1)';
  const w=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json(invalid));
  const res=await w.fetch(req(),config);assert.equal(res.status,200);assert.deepEqual((await res.json()).products,[]);
});
test('provider quota and malformed or unsuccessful payload never leak upstream contents',async()=>{
  for(const [provider,status] of [[()=>new Response('secret debug output',{status:429}),429],[()=>Response.json({jsonrpc:'2.0',id:1,error:{message:'secret debug output'}}),502],[()=>new Response('not JSON'),502],[()=>Response.json({jsonrpc:'2.0',id:1,result:{structuredContent:{ucp:{status:'failure'},products:[]}}}),502]]){
    const w=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):provider());
    const res=await w.fetch(req(),config);assert.equal(res.status,status);assert.ok(!(await res.text()).includes('secret debug output'));
  }
});
test('an overlapping request does not start another upstream call',async()=>{
  let release,entered;const wait=new Promise(r=>release=r),started=new Promise(r=>entered=r);
  let calls=0;const w=createWorker(async(url)=>{calls++;if(url.includes('access_token')){entered();await wait;return Response.json({access_token:'test'});}return Response.json(sample);});
  const first=w.fetch(req(),config);await started;
  assert.equal((await w.fetch(req(),config)).status,429);release();assert.equal((await first).status,200);assert.equal(calls,2);
});

test('reuses credentials only until provider rejects the token',async(t)=>{
  t.mock.timers.enable({apis:['Date'],now:100000});
  let tokens=0,searches=0;
  const w=createWorker(async(url,init)=>{
    if(url.includes('access_token'))return Response.json({access_token:'token-'+(++tokens),expires_in:3600});
    searches++;
    assert.equal(init.headers.Authorization,'Bearer token-'+tokens);
    if(searches===2)return new Response('',{status:401});
    return Response.json(sample);
  });
  assert.equal((await w.fetch(req('category=jackets'),config)).status,200);
  t.mock.timers.tick(501);
  assert.equal((await w.fetch(req('category=shirts'),config)).status,502);
  assert.equal(tokens,1);
  t.mock.timers.tick(501);
  assert.equal((await w.fetch(req('category=pants'),config)).status,200);
  assert.equal(tokens,2);
});
test('catalog results are fetched fresh for each query and credentials rotate safely',async(t)=>{
  t.mock.timers.enable({apis:['Date'],now:100000});
  let tokens=0,searches=0;
  const w=createWorker(async(url,init)=>{
    if(url.includes('access_token')){
      const body=JSON.parse(init.body);assert.equal(body.client_secret,tokens===0?'test-secret':'rotated-secret');
      return Response.json({access_token:'token-'+(++tokens),expires_in:3600});
    }
    assert.equal(init.headers.Authorization,'Bearer token-'+tokens);
    searches++;return Response.json(sample);
  });
  assert.equal((await w.fetch(req('category=jackets'),config)).status,200);
  t.mock.timers.tick(501);
  assert.equal((await w.fetch(req('category=jackets'),config)).status,200);
  assert.equal(tokens,1);
  t.mock.timers.tick(501);
  assert.equal((await w.fetch(req('category=jackets'),{...config,SHOPIFY_CLIENT_SECRET:'rotated-secret'})).status,200);
  assert.equal(tokens,2);assert.equal(searches,3);
});

test('developer Discover shell has a strict CSP, requests no upstream and exposes no credentials',async()=>{
  const w=createWorker(noCalls);
  const page=await w.fetch(new Request('https://sway.test/dev/discover'),config);
  assert.equal(page.status,200);
  assert.match(page.headers.get('Content-Type'),/text\/html/);
  assert.equal(page.headers.get('Cache-Control'),'no-store');
  assert.equal(page.headers.get('Referrer-Policy'),'no-referrer');
  assert.equal(page.headers.get('X-Frame-Options'),'DENY');
  const csp=page.headers.get('Content-Security-Policy');
  assert.match(csp,/connect-src 'self'/);assert.match(csp,/frame-ancestors 'none'/);
  const html=await page.text();
  const nonce=csp.match(/script-src 'nonce-([^']+)'/)[1];
  assert.ok(html.includes('<script nonce="'+nonce+'">'));
  assert.ok(!html.includes(config.SWAY_DEV_TOKEN));
  assert.ok(!html.includes(config.SHOPIFY_CLIENT_SECRET));
  assert.ok(html.includes('/v1/catalog/search?'));
  assert.ok(html.includes('Retailer photo unavailable'));
  assert.ok(html.includes('img.src=url'));
  assert.ok(!html.includes('localStorage'));assert.ok(!html.includes('sessionStorage'));
  const js=html.match(/<script[^>]*>([\s\S]*?)<\/script>/)[1];
  assert.doesNotThrow(()=>new Function(js));
  assert.ok(js.includes('/\\s/.test(token)'));
});

test('only exact authorized seller, product, variant and image expose try-on ID; permission reference stays server-side',async()=>{
  const fixture=structuredClone(sample);const p=fixture.result.structuredContent.products[0];
  p.media[0].url='https://cdn.shopify.com/s/files/1/2/jacket.jpg?v=1';
  const entry={id:'approved-jacket',product_id:p.id,variant_id:p.variants[0].id,seller_domain:p.variants[0].seller.domain,image_url:p.media[0].url,category:'tops',photo_type:'flat-lay',permission_ref:'test-permission',expires_at:'2099-01-01T00:00:00Z'};
  for(const [override,expected] of [[{},true],[{seller_domain:'other.example'},false],[{product_id:'wrong'},false],[{variant_id:'wrong'},false],[{image_url:p.media[0].url+'2'},false]]){
    const w=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json(fixture));
    const res=await w.fetch(req(),{...config,SWAY_SAMPLE_ONLY:'true',HF_TOKEN:'hf_test',SWAY_APPROVED_GARMENTS:JSON.stringify([{...entry,...override}])});
    const body=await res.json();assert.equal(body.try_on_allowed,expected);assert.equal(body.products[0].offers[0].try_on_id,expected?'approved-jacket':undefined);assert.ok(!JSON.stringify(body).includes('test-permission'));
  }
});


const guestReq=(q='',ip='203.0.113.10')=>new Request('https://sway.test/v1/discover?'+q,{headers:ip?{'CF-Connecting-IP':ip}:{}});
const allow={limit:async()=>({success:true})};
const guestEnv={...config,SWAY_PUBLIC_CATALOG_ENABLED:'true',CATALOG_CLIENT_LIMIT:allow,CATALOG_EDGE_LIMIT:allow};
test('guest browsing is read only and does not require the developer token',async()=>{
  const w=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'private-provider-token'}):Response.json(sample));
  const response=await w.fetch(guestReq('category=jackets'),guestEnv);
  assert.equal(response.status,200);
  const result=await response.json();
  assert.equal(result.products[0].title,'Jacket');
  assert.equal(result.try_on_allowed,false);
  assert.equal(result.products[0].offers[0].try_on_id,undefined);
  assert.ok(!JSON.stringify(result).includes('private-provider-token'));
  assert.equal((await w.fetch(req('','wrong'),guestEnv)).status,401);
  assert.equal((await w.fetch(new Request('https://sway.test/v1/try-on',{method:'POST'}),{...guestEnv,SWAY_SAMPLE_ONLY:'true',HF_TOKEN:'test'})).status,401);
});
test('guest browsing fails closed without controls and throttles before provider',async()=>{
  let calls=0;const w=createWorker(()=>{calls++;return noCalls();});
  for(const env of [config,{...guestEnv,SWAY_PUBLIC_CATALOG_ENABLED:'false'},{...guestEnv,CATALOG_CLIENT_LIMIT:undefined},{...guestEnv,CATALOG_EDGE_LIMIT:undefined}])assert.equal((await w.fetch(guestReq(),env)).status,503);
  assert.equal((await w.fetch(guestReq('',''),guestEnv)).status,503);
  for(const key of ['CATALOG_CLIENT_LIMIT','CATALOG_EDGE_LIMIT'])assert.equal((await w.fetch(guestReq(),{...guestEnv,[key]:{limit:async()=>({success:false})}})).status,429);
  assert.equal((await w.fetch(guestReq('category=bad'),guestEnv)).status,400);
  assert.equal(calls,0);
});

test('guest sees no try-on identifier even for explicitly authorized garments',async()=>{
  const fixture=structuredClone(sample);const p=fixture.result.structuredContent.products[0];
  p.media[0].url='https://cdn.shopify.com/s/files/1/2/jacket.jpg?v=1';
  const entry={id:'approved-jacket',product_id:p.id,variant_id:p.variants[0].id,seller_domain:p.variants[0].seller.domain,image_url:p.media[0].url,category:'tops',photo_type:'flat-lay',permission_ref:'test-permission',expires_at:'2099-01-01T00:00:00Z'};
  const w=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json(fixture));
  const env={...guestEnv,SWAY_SAMPLE_ONLY:'true',HF_TOKEN:'hf_test',SWAY_APPROVED_GARMENTS:JSON.stringify([entry])};
  const dev=await (await w.fetch(req(),env)).json();assert.equal(dev.products[0].offers[0].try_on_id,'approved-jacket');
  const guestWorker=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json(fixture));
  const guest=await (await guestWorker.fetch(guestReq(),env)).json();assert.equal(guest.try_on_allowed,false);assert.equal(guest.products[0].offers[0].try_on_id,undefined);
});

test('guest review signals are optional, validated, and never fabricated as trends',async()=>{
  const fixture=structuredClone(sample);const p=fixture.result.structuredContent.products[0];
  p.rating={value:4.8,count:125,scale_min:1,scale_max:5};
  p.variants[0].rating={value:6,count:9,scale_min:1,scale_max:5};
  const worker=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json(fixture));
  const res=await worker.fetch(guestReq(),guestEnv);
  assert.equal(res.status,200);
  const body=await res.json();assert.deepEqual(body.products[0].offers[0].rating,{value:4.8,count:125});
  assert.equal(body.products[0].offers[0].trending,undefined);
  const none=structuredClone(fixture);delete none.result.structuredContent.products[0].rating;
  const worker2=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json(none));
  assert.equal((await (await worker2.fetch(guestReq(),guestEnv)).json()).products[0].offers[0].rating,null);
});

test('live failure diagnostics identify phase without leaking secrets or bypassing limits',async()=>{
  const secret='sensitive upstream detail';
  for(const binding of ['CATALOG_CLIENT_LIMIT','CATALOG_EDGE_LIMIT']){
    let calls=0;
    const w=createWorker(async()=>{calls++;throw new Error(secret)});
    const res=await w.fetch(guestReq(),{...guestEnv,[binding]:{limit:async()=>{throw new TypeError(secret)}}});
    assert.equal(res.status,503);assert.equal(calls,0);
    const body=await res.json();assert.equal(body.code,binding==='CATALOG_CLIENT_LIMIT'?'CATALOG_CLIENT_LIMIT_TRANSPORT_OR_RUNTIME':'CATALOG_EDGE_LIMIT_TRANSPORT_OR_RUNTIME');
    assert.ok(!JSON.stringify(body).includes(secret));
  }
  const cases=[
    ['CATALOG_AUTH_TRANSPORT_OR_RUNTIME',async()=>{throw new TypeError(secret)}],
    ['CATALOG_AUTH_HTTP_401',async()=>new Response(secret,{status:401})],
    ['CATALOG_AUTH_INVALID_JSON',async()=>new Response(secret)],
    ['CATALOG_SEARCH_TRANSPORT_OR_RUNTIME',async(url)=>{if(url.includes('access_token'))return Response.json({access_token:'test'});throw new TypeError(secret)}],
    ['CATALOG_SEARCH_RESPONSE_INVALID_JSON',async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):new Response(secret)],
    ['CATALOG_SEARCH_RESPONSE_RPC_REJECTED',async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json({jsonrpc:'2.0',id:1,error:{message:secret}})],
    ['CATALOG_NORMALIZE_INVALID_RESULT',async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json({jsonrpc:'2.0',id:1,result:{structuredContent:{ucp:{status:'failure'},products:[]}}})]
  ];
  for(const [code,fetcher] of cases){
    const res=await createWorker(fetcher).fetch(guestReq(),guestEnv);
    assert.equal(res.status,502);const body=await res.json();assert.equal(body.code,code);
    assert.ok(!JSON.stringify(body).includes(secret));assert.ok(!JSON.stringify(body).includes(config.SHOPIFY_CLIENT_SECRET));
  }
});

test('both deployment configurations opt in to secure fetch redirect rejection',()=>{
  for(const file of ['wrangler.jsonc','wrangler.dashboard.jsonc']){
    const config=JSON.parse(readFileSync(new URL(file,import.meta.url),'utf8'));
    assert.ok(config.compatibility_flags.includes('fetch_redirect_error'),file);
    assert.ok(!config.compatibility_flags.includes('no_fetch_redirect_error'),file);
  }
});


test('403 token diagnostics classify only response format and do not expose upstream content',async()=>{
  for(const [type,suffix] of [['text/html; charset=utf-8','HTML'],['application/json','JSON'],['application/problem+json','JSON'],['text/plain','OTHER']]){
    let calls=0;const w=createWorker(async(url,init)=>{
      calls++;assert.equal(url,'https://api.shopify.com/auth/access_token');assert.equal(init.headers['User-Agent'],'SWAY-Catalog/1.0');
      return new Response('secret provider body',{status:403,headers:{'Content-Type':type}});
    });
    const res=await w.fetch(guestReq(),guestEnv);assert.equal(res.status,502);const body=await res.json();
    assert.equal(body.code,'CATALOG_AUTH_HTTP_403_'+suffix);assert.ok(!JSON.stringify(body).includes('secret provider body'));assert.equal(calls,1);
  }
});

test('UCP discovery errors report only allowlisted fixed labels, never upstream content',async()=>{
  const secret='private provider body / access token';
  for(const [http,code,expected] of [
    [400,'invalid_profile_url','HTTP_400_INVALID_PROFILE_URL'],
    [422,'profile_malformed','HTTP_422_PROFILE_MALFORMED'],
    [422,'version_unsupported','HTTP_422_VERSION_UNSUPPORTED'],
    [424,'profile_unreachable','HTTP_424_PROFILE_UNREACHABLE'],
    [422,secret,'HTTP_422']
  ]){
    const w=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'token'}):
      Response.json({jsonrpc:'2.0',id:1,error:{code:-32001,message:secret,data:{code,content:secret}}},{status:http}));
    const res=await w.fetch(req(),config);
    assert.equal(res.status,502);
    assert.equal(res.headers.get('Cache-Control'),'no-store');
    const body=await res.json();
    assert.equal(body.code,'CATALOG_SEARCH_RESPONSE_'+expected);
    assert.ok(!JSON.stringify(body).includes(secret));
  }
});
test('oversized, malformed and non-JSON 422 bodies retain generic error',async()=>{
  for(const provider of [
    ()=>new Response('x'.repeat(16001),{status:422,headers:{'Content-Type':'application/json'}}),
    ()=>new Response('not JSON',{status:422,headers:{'Content-Type':'application/json'}}),
    ()=>new Response('<html>private data</html>',{status:422,headers:{'Content-Type':'text/html'}})
  ]){
    const w=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'token'}):provider());
    const res=await w.fetch(req(),config);
    assert.equal(res.status,502);
    assert.deepEqual(await res.json(),{error:'Catalog provider unavailable.',code:'CATALOG_SEARCH_RESPONSE_HTTP_422'});
  }
});

test('brand names combine with category and retailer filters without asserting an exact brand match',async()=>{
  const w=createWorker(async(url,init)=>{
    if(url.includes('access_token'))return Response.json({access_token:'test'});
    const catalog=JSON.parse(init.body).params.arguments.catalog;
    assert.equal(catalog.query,'H&M jackets');
    assert.deepEqual(catalog.filters.shops,['merchant.example']);
    assert.equal(catalog.pagination.cursor,'opaque+/=');
    return Response.json(sample);
  });
  const query=new URLSearchParams({q:'H&M',category:'jackets',shop:'merchant.example',cursor:'opaque+/='});
  const result=await w.fetch(guestReq(query.toString()),guestEnv);
  assert.equal(result.status,200);
});
test('dedicated catalog approval does not expose try-on identifiers to guests',async()=>{
  const fixture=structuredClone(sample);const p=fixture.result.structuredContent.products[0];
  p.media[0].url='https://cdn.shopify.com/s/files/1/2/jacket.jpg?v=1';
  const entry={id:'approved-jacket',product_id:p.id,variant_id:p.variants[0].id,seller_domain:p.variants[0].seller.domain,image_url:p.media[0].url,category:'tops',photo_type:'flat-lay',permission_ref:'test-permission',expires_at:'2099-01-01T00:00:00Z'};
  const make=()=>createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json(fixture));
  const env={...guestEnv,SWAY_SAMPLE_ONLY:'true',SWAY_PROVIDER:'hf-dedicated',SWAY_BETA_ENABLED:'true',SWAY_BETA_CATALOG_TRY_ON_ENABLED:'true',HF_TOKEN:'hf_test',SWAY_APPROVED_GARMENTS:JSON.stringify([entry])};
  const dev=await (await make().fetch(req(),env)).json();assert.equal(dev.products[0].offers[0].try_on_id,'approved-jacket');
  const guest=await (await make().fetch(guestReq(),env)).json();assert.equal(guest.try_on_allowed,false);assert.equal(guest.products[0].offers[0].try_on_id,undefined);
});


test('guest catalog metadata is opt-in, dedicated only, exact variant and current permission',async()=>{
  const fixture=structuredClone(sample);const p=fixture.result.structuredContent.products[0];
  p.media[0].url='https://cdn.shopify.com/s/files/1/2/jacket.jpg?v=1';
  const entry={id:'approved-jacket',product_id:p.id,variant_id:p.variants[0].id,seller_domain:p.variants[0].seller.domain,image_url:p.media[0].url,category:'tops',photo_type:'flat-lay',permission_ref:'test-permission',expires_at:'2099-01-01T00:00:00Z'};
  const env={...guestEnv,SWAY_SAMPLE_ONLY:'true',SWAY_PROVIDER:'hf-dedicated',SWAY_BETA_ENABLED:'true',SWAY_BETA_CATALOG_TRY_ON_ENABLED:'true',SWAY_GUEST_ENROLL_ENABLED:'true',SWAY_GUEST_CATALOG_TRY_ON_ENABLED:'true',HF_TOKEN:'hf_test',HF_DEDICATED_URL:'https://sway-test.hf.space/render',HF_DEDICATED_KEY:'x'.repeat(64),SUPABASE_URL:'https://sway-test.supabase.co',SUPABASE_SERVER_KEY:'test',SWAY_APPROVED_GARMENTS:JSON.stringify([entry])};
  for(const [overrides,expected] of [[{},true],[{SWAY_GUEST_CATALOG_TRY_ON_ENABLED:'false'},false],[{SWAY_GUEST_ENROLL_ENABLED:'false'},false],[{SWAY_PROVIDER:'huggingface'},false],[{HF_DEDICATED_KEY:''},false],[{SWAY_APPROVED_GARMENTS:JSON.stringify([{...entry,variant_id:'other'}])},false],[{SWAY_APPROVED_GARMENTS:JSON.stringify([{...entry,expires_at:'2000-01-01'}])},false]]){
    const w=createWorker(async(url)=>url.includes('access_token')?Response.json({access_token:'test'}):Response.json(fixture));
    const response=await w.fetch(guestReq(),{...env,...overrides});
    assert.equal(response.status,200);const body=await response.json();
    assert.equal(body.try_on_allowed,expected);assert.equal(body.products[0].offers[0].try_on_id,expected?'approved-jacket':undefined);
    assert.ok(!JSON.stringify(body).includes('test-permission'));
  }
});

// The provider can return accessories even for a clothing query; both catalog routes
// use the same normalization and keep the provider's opaque next-page cursor.
test('clothing MVP filters accessories and unknown products, retaining cursor and clothing',async()=>{
  const payload=structuredClone(sample);
  const base=payload.result.structuredContent.products[0];
  const titles=['H&M Belt Black NWT XS','Zara Sunglasses','Hat','Leather Shoes','Shirt Button Replacement','Mystery item','Jacket Belt','Cotton T-shirt','Wool Sweater','Linen Shorts','Denim Skirt','Summer Dress','Utility Jumpsuit','Fleece Hoodie','Blue Jeans'];
  payload.result.structuredContent.products=titles.map((title,i)=>({...base,id:'p'+(i+10),title,variants:[{...base.variants[0],id:'v'+i}]}));
  const w=createWorker(async(url,init)=>{
    if(url.includes('/auth/'))return Response.json({access_token:'provider-token',expires_in:3600});
    assert.equal(JSON.parse(init.body).params.arguments.catalog.query,'clothing');
    return Response.json(payload);
  });
  const response=await w.fetch(guestReq(),guestEnv);
  assert.equal(response.status,200);
  const result=await response.json();
  assert.deepEqual(result.products.map(p=>p.title),titles.slice(7));
  assert.equal(result.partial,true);
  assert.equal(result.next_cursor,'opaque+/=');
  assert.equal(result.try_on_allowed,false);
});
test('unsupported accessory category is rejected before provider or GPU use',async()=>{
  const w=createWorker(noCalls);
  for(const category of ['hats','shoes','sunglasses','belts','bags'])assert.equal((await w.fetch(req('category='+category),config)).status,400);
});
test('an accessory variant cannot inherit an apparel product placement',async()=>{
  const payload=structuredClone(sample);
  const product=payload.result.structuredContent.products[0];
  product.variants[0].title='Replacement belt';
  const w=createWorker(async url=>url.includes('/auth/')?Response.json({access_token:'token',expires_in:3600}):Response.json(payload));
  const result=await (await w.fetch(req(),config)).json();
  assert.deepEqual(result.products,[]);assert.equal(result.next_cursor,'opaque+/=');
});
