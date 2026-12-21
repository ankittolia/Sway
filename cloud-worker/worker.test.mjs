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
