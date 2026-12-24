import {approvedGarments,approvedOffer} from './approved-garments.mjs';
// Read-only Shopify Global Catalog development adapter. No product persistence or AI image use.
const TOKEN_URL='https://api.shopify.com/auth/access_token';
const PROVIDER_AGENT='SWAY-Catalog/1.0';
const CATALOG_URL='https://catalog.shopify.com/api/ucp/mcp';
const VERSION='2026-08-25';
const PROFILE_URL='https://late-lab-917csway-api-dev.ankit-tolia.workers.dev/.well-known/ucp';
const ucp='https://ucp.dev/'+VERSION;
const search='dev.ucp.shopping.catalog.search', lookup='dev.ucp.shopping.catalog.lookup';
export const profile={ucp:{version:VERSION,services:{'dev.ucp.shopping':[{version:VERSION,spec:ucp+'/specification/overview',transport:'mcp',schema:ucp+'/services/shopping/mcp.openrpc.json'}]},capabilities:{
  [search]:[{version:VERSION,spec:ucp+'/specification/catalog/search',schema:ucp+'/schemas/shopping/catalog_search.json'}],
  [lookup]:[{version:VERSION,spec:ucp+'/specification/catalog/lookup',schema:ucp+'/schemas/shopping/catalog_lookup.json'}],
  'dev.shopify.catalog.global':[{version:VERSION,spec:'https://shopify.dev/docs/agents/catalog/global-catalog',schema:'https://shopify.dev/ucp/schemas/'+VERSION+'/shopify_catalog_global.json',extends:[search,lookup]}]
},payment_handlers:{}}};
export const catalogConfigured=env=>env.SWAY_CATALOG_ENABLED==='true'&&!!env.SHOPIFY_CLIENT_ID&&!!env.SHOPIFY_CLIENT_SECRET&&typeof env.SWAY_DEV_TOKEN==='string'&&env.SWAY_DEV_TOKEN.length>=32;
// Guest browsing is read-only; never reuse the developer/GPU authorization.
export const guestCatalogConfigured=env=>catalogConfigured(env)&&env.SWAY_PUBLIC_CATALOG_ENABLED==='true'&&typeof env.CATALOG_CLIENT_LIMIT?.limit==='function'&&typeof env.CATALOG_EDGE_LIMIT?.limit==='function';
class CatalogError extends Error{constructor(status,message,reason='REJECTED'){super(message);this.status=status;this.reason=reason;}}
const fail=(status,message,reason)=>{throw new CatalogError(status,message,reason);};
// Only fixed diagnostic labels; never propagate an exception message, request, token or provider body.
const failureReason=e=>e instanceof CatalogError?e.reason:e instanceof SyntaxError?'INVALID_JSON':e?.name==='TimeoutError'||e?.name==='AbortError'?'TIMEOUT':e instanceof TypeError?'TRANSPORT_OR_RUNTIME':'UNEXPECTED';
const categories={all:'clothing',jackets:'jackets',shirts:'shirts','t-shirts':'t-shirts',hoodies:'hoodies',sweaters:'sweaters',pants:'pants',shorts:'shorts',skirts:'skirts',dresses:'dresses',jumpsuits:'jumpsuits'};
// Shopify search is relevance-based, not a guaranteed apparel taxonomy.
// Fail closed on ambiguous titles; preserve pagination rather than fan out for more results.
// Deliberately conservative: a garment described alongside an accessory may be skipped.
const apparelTitle=/\b(?:jackets?|coats?|blazers?|parkas?|anoraks?|vests?|waistcoats?|shirts?|t[- ]?shirts?|tees?|blouses?|polos?|tops?|tunics?|hoodies?|sweaters?|sweatshirts?|cardigans?|pullovers?|knitwear|pants|trousers|jeans|chinos|joggers|leggings|shorts|skirts?|dress(?:es)?|jumpsuits?|rompers?|overalls|dungarees)\b/i;
const accessoryTitle=/\b(?:belts?|sunglasses|eyeglasses|glasses|eyewear|hats?|caps?|beanies?|shoes?|sneakers?|boots?|sandals?|heels?|slippers?|loafers?|bags?|handbags?|purses?|wallets?|backpacks?|scarves|scarfs?|watches|watch|jewelry|jewellery|necklaces?|earrings?|bracelets?|rings?|ties?|bowties?|gloves?|socks?|keychains?|shoeclips?|brooches?|pins?|patches?|buckles?|replacement|sewing)\b/i;
export const isClothingTitle=title=>typeof title==='string'&&apparelTitle.test(title)&&!accessoryTitle.test(title);

function parse(url){
  const p=url.searchParams;
  const allowed=new Set(['q','category','shop','color','size','max_price_cents','cursor','limit']);
  for(const k of p.keys())if(!allowed.has(k)||p.getAll(k).length!==1)fail(400,'Invalid search parameter');
  const q=(p.get('q')||'').trim(), category=p.get('category')||'all';
  if(q.length>120||!Object.hasOwn(categories,category))fail(400,'Invalid search or category');
  const query=[q,categories[category]].filter(Boolean).join(' ');
  const filters={ships_to:{country:'US'},available:true};
  const shop=p.get('shop');
  if(shop){if(shop.length>253||!/^([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/i.test(shop))fail(400,'Invalid retailer domain');filters.shops=[shop.toLowerCase()];}
  const attrs=[];
  for(const [key,name] of [['color','Color'],['size','Size']]){
    const val=p.get(key);if(val!==null){if(!val.trim()||val.length>40)fail(400,'Invalid '+key);attrs.push({name,values:[val.trim()]});}
  }
  if(attrs.length)filters.attributes=attrs;
  const price=p.get('max_price_cents'); if(price!==null){if(!/^\d{1,7}$/.test(price)||Number(price)<1)fail(400,'Invalid maximum price');filters.price={max:Number(price)};}
  const limit=p.get('limit')??'12';if(!/^\d{1,2}$/.test(limit)||Number(limit)<1||Number(limit)>20)fail(400,'Invalid page size');
  const cursor=p.get('cursor');if(cursor!==null&&(!cursor||cursor.length>2048))fail(400,'Invalid cursor');
  return {query,filters,context:{address_country:'US'},pagination:{limit:Number(limit),...(cursor?{cursor}:{})}};
}
// Only published, fixed UCP error labels are exposed. Never forward free-form messages.
const discoveryCodes=new Map([
  ['invalid_profile_url','INVALID_PROFILE_URL'],
  ['profile_unreachable','PROFILE_UNREACHABLE'],
  ['profile_malformed','PROFILE_MALFORMED'],
  ['version_unsupported','VERSION_UNSUPPORTED'],
  ['capabilities_incompatible','CAPABILITIES_INCOMPATIBLE']
]);
async function boundedJson(res,max){
  if(!res.body)fail(502,'Empty catalog response','EMPTY_BODY');
  const reader=res.body.getReader(), decoder=new TextDecoder();let size=0,body='';
  try{for(;;){const {done,value}=await reader.read();if(done)break;size+=value.byteLength;if(size>max)fail(502,'Catalog response too large','BODY_LIMIT');body+=decoder.decode(value,{stream:true});}return JSON.parse(body+decoder.decode());}
  finally{await reader.cancel().catch(()=>{});}
}
async function responseJson(res,max,auth=false){
  if(!res.ok){
    const type=res.headers.get('content-type')?.split(';')[0].trim().toLowerCase();
    const isJson=type==='application/json'||type?.endsWith('+json');
    let suffix=auth&&res.status===403?(type==='text/html'?'_HTML':isJson?'_JSON':'_OTHER'):'';
    if(!auth&&[400,422,424].includes(res.status)&&isJson){
      // Bounded parse for protocol negotiation errors; unknown/malformed bodies retain HTTP status.
      try{
        const data=await boundedJson(res,16_000);
        const label=data?.jsonrpc==='2.0'&&data.id===1&&data.error?.code===-32001
          ?discoveryCodes.get(data.error.data?.code):null;
        if(label)suffix='_'+label;
      }catch{}
    }else{
      try{await res.body?.cancel();}catch{}
    }
    fail(res.status===429?429:502,res.status===429?'Catalog busy. Try again later.':'Catalog provider unavailable.','HTTP_'+res.status+suffix);
  }
  return boundedJson(res,max);
}
function safeUrl(s){try{const u=new URL(s);return u.protocol==='https:'&&!u.username&&!u.password&&!u.port&&s.length<=4096?s:null;}catch{return null;}}
const str=(v,max=300)=>typeof v==='string'&&v.length<=max?v:null;
const money=v=>Number.isSafeInteger(v?.amount)&&v.amount>=0&&/^[A-Z]{3}$/.test(v.currency)?{amount:v.amount,currency:v.currency}:null;
// Optional provider review signals, not sales or real-time trend measurements.
function rating(v){return Number.isFinite(v?.value)&&v.value>=1&&v.value<=5&&v.scale_min===1&&v.scale_max===5&&Number.isSafeInteger(v.count)&&v.count>0?{value:v.value,count:v.count}:null;}
function image(media){return Array.isArray(media)?media.find(m=>m?.type==='image'&&safeUrl(m.url))?.url??null:null;}
function normalize(result,env){
  const approved=approvedGarments(env);
  if(result?.ucp?.status!=='success'||!Array.isArray(result.products)||result.messages?.some?.(m=>['unrecoverable','error'].includes(m?.type)))fail(502,'Invalid catalog result','INVALID_RESULT');
  const products=[];
  for(const p of result.products.slice(0,20)){
    if(!str(p?.id)||!str(p?.title)||!isClothingTitle(p.title)||!Array.isArray(p.variants))continue;
    const offers=[];
    for(const v of p.variants.slice(0,50)){
      const url=safeUrl(v?.url), price=money(v?.price);
      if(!url||!price||!str(v.id)||!str(v.seller?.name)||!str(v.seller?.domain)||accessoryTitle.test(v.title??''))continue;
      offers.push({id:v.id,title:str(v.title)||p.title,seller:{name:v.seller.name,domain:v.seller.domain},url,price,list_price:money(v.list_price),available:typeof v.availability?.available==='boolean'?v.availability.available:null,options:Array.isArray(v.options)?v.options.slice(0,20).filter(o=>str(o?.name,80)&&str(o?.label,120)).map(o=>({name:o.name,label:o.label})):[],image_url:image(v.media),rating:rating(v.rating)??rating(p.rating)});
    }
    if(offers.length){
      const product={id:p.id,title:p.title,image_url:image(p.media),offers};
      for(const offer of offers){const match=approvedOffer(approved,product,offer);if(match)offer.try_on_id=match.id;}
      products.push(product);
    }
  }
  const cursor=result.pagination?.has_next_page===true?str(result.pagination.cursor,2048):null;
  return {source:'shopify',products,next_cursor:cursor,partial:products.length!==result.products.length,try_on_allowed:products.some(p=>p.offers.some(o=>!!o.try_on_id))};
}
export function createCatalog(fetcher,guestTryOnConfigured=()=>false){
  // Isolate-local token cache only; no catalog data cache or persistence.
  let cached=null,pending=null,active=false,lastSearch=0;
  async function token(env){
    const same=x=>x?.id===env.SHOPIFY_CLIENT_ID&&x?.secret===env.SHOPIFY_CLIENT_SECRET;
    if(same(cached)&&cached.until>Date.now())return cached.token;
    if(same(pending))return pending.promise;
    const entry={id:env.SHOPIFY_CLIENT_ID,secret:env.SHOPIFY_CLIENT_SECRET};
    entry.promise=(async()=>{
      const res=await fetcher(TOKEN_URL,{method:'POST',redirect:'error',signal:AbortSignal.timeout(10000),headers:{'Content-Type':'application/json','User-Agent':PROVIDER_AGENT,Accept:'application/json'},body:JSON.stringify({grant_type:'client_credentials',client_id:entry.id,client_secret:entry.secret})});
      const data=await responseJson(res,32_000,true);
      if(!str(data.access_token,16000)||!data.access_token)fail(502,'Catalog authentication unavailable','MISSING_TOKEN');
      const seconds=Number(data.expires_in??3600);
      if(Number.isFinite(seconds)&&seconds>60)cached={id:entry.id,secret:entry.secret,token:data.access_token,until:Date.now()+Math.min(seconds-60,3540)*1000};
      return data.access_token;
    })();
    pending=entry;try{return await entry.promise;}finally{if(pending===entry)pending=null;}
  }
  return async (request,env,json,matches)=>{
    const lookupRequest=new URL(request.url).pathname==='/v1/catalog/lookup';
    const guest=new URL(request.url).pathname==='/v1/discover'||lookupRequest;
    if(guest ? !guestCatalogConfigured(env) : !catalogConfigured(env))return json(503,{error:'Catalog unavailable. Try again later.'});
    const auth=request.headers.get('authorization')||'';
    if(!guest&&(auth.length>512||!await matches(auth,'Bearer '+env.SWAY_DEV_TOKEN)))return json(401,{error:'Unauthorized'});
    let admitted=false,stage='INPUT';
    try{
      const url=new URL(request.url);if(url.search.length>4096)fail(400,'Query too long');
      const ids=lookupRequest?url.searchParams.getAll('id'):null;
      if(lookupRequest&&(!ids.length||ids.length>20||ids.some(id=>!/^gid:\/\/shopify\/(?:p|Product|ProductVariant)\/[A-Za-z0-9_-]{1,180}$/.test(id))))fail(400,'Invalid lookup identifiers');
      const catalog=lookupRequest?{ids:[...new Set(ids)],context:{address_country:'US',currency:'USD'}}:parse(url);
      if(guest){
        // Trust the Cloudflare-injected connecting IP, not an app-controlled identifier or X-Forwarded-For.
        const ip=request.headers.get('CF-Connecting-IP');
        if(!ip||ip.length>64)fail(503,'Catalog temporarily unavailable.');
        stage='CLIENT_LIMIT';
        const client=await env.CATALOG_CLIENT_LIMIT.limit({key:ip});
        if(!client.success)fail(429,'Too many searches. Try again shortly.');
        stage='EDGE_LIMIT';
        const edge=await env.CATALOG_EDGE_LIMIT.limit({key:'guest-catalog'});
        if(!edge.success)fail(429,'Catalog busy. Try again shortly.');
      }
      // Best-effort isolate admission only. Production requires distributed per-tester quotas.
      stage='ADMISSION';
      if(active||Date.now()-lastSearch<500)fail(429,'Catalog busy. Try again shortly.');
      active=true;admitted=true;lastSearch=Date.now();
      stage='AUTH';
      const accessToken=await token(env);
      stage='SEARCH';
      const res=await fetcher(CATALOG_URL,{method:'POST',redirect:'error',signal:AbortSignal.timeout(12000),headers:{'Content-Type':'application/json','User-Agent':PROVIDER_AGENT,Accept:'application/json',Authorization:'Bearer '+accessToken},body:JSON.stringify({jsonrpc:'2.0',id:1,method:'tools/call',params:{name:lookupRequest?'lookup_catalog':'search_catalog',arguments:{meta:{'ucp-agent':{profile:PROFILE_URL}},catalog}}})});
      if(res.status===401)cached=null;
      stage='SEARCH_RESPONSE';
      const data=await responseJson(res,2_000_000);
      if(data?.jsonrpc!=='2.0'||data.id!==1||data.error||data.result?.isError)fail(502,'Catalog provider rejected search','RPC_REJECTED');
      stage='NORMALIZE';
      const result=normalize(data.result?.structuredContent,env);
      if(guest&&!guestTryOnConfigured(env)){
        // Expose approved opaque IDs only in the explicitly enabled dedicated guest pilot.
        for(const p of result.products)for(const o of p.offers)delete o.try_on_id;
        result.try_on_allowed=false;
      }
      return json(200,result);
    }catch(e){
      const limiterFailure=stage==='CLIENT_LIMIT'||stage==='EDGE_LIMIT';
      const status=e instanceof CatalogError?e.status:limiterFailure?503:502;
      const code='CATALOG_'+stage+'_'+failureReason(e);
      if(status>=500)console.warn('Catalog request failed',{code,status});
      return json(status,{error:e instanceof CatalogError?e.message:'Catalog unavailable. Try again.',code});
    }
    finally{if(admitted)active=false;}
  };
}



