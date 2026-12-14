(()=>{
for(const kind of ['reg','gift']){
const p=document.getElementById('xr-'+kind), field=k=>p.querySelector('[data-f="'+k+'"]'),gift=kind==='gift';
let rows=[],busy=false,enabled=false;
const fmtTime=v=>v?new Date(v*1000).toLocaleString():'—';
function draw(){
 const line=(fields,tag)=>{let tr=document.createElement('tr');for(let v of fields){let td=document.createElement(tag);td.textContent=v;tr.append(td)}return tr};
 p.querySelector('thead').replaceChildren(line(gift?['兑换码','物品 ID','件数','截止','状态','角色 ID','操作时间']:['注册码','状态','账号','使用时间'],'th'));
 const body=p.querySelector('tbody');body.replaceChildren();
 for(const r of rows){let tr=line(gift?[r.code,r.item,r.qty,fmtTime(r.expires),r.status,r.target||'—',fmtTime(r.time)]:[r.code,r.status,r.target||'—',fmtTime(r.time)],'td');tr.onclick=()=>field('code').value=r.code;body.append(tr)}
 p.querySelector('[data-count]').textContent='最近 '+rows.length+' 条（最多 1000） · 未使用 '+rows.filter(x=>x.status==='未使用').length;
 document.getElementById('note-'+kind).textContent=gift?'每码限用一次':'强制邀请码：'+(enabled?'已开启':'已关闭');
}
async function act(op){
 if(busy)return;busy=true;
 try{
 const b={kind,op,code:field('code').value.trim().toUpperCase(),enabled:!enabled};
 if(op==='export'){
 const list=rows.filter(x=>x.status==='未使用').map(x=>x.code);
 if(!list.length)throw Error('没有可导出的未用码');
 window.chrome.webview.postMessage({type:'export',kind,list});return}
 if(op==='generate'){for(let k of gift?['n','item','qty','days']:['n']){b[k]=Number(field(k).value);if(!Number.isSafeInteger(b[k])||b[k]<1)throw Error('请正确填写参数')}}
 if(op==='claim'){b.target=state.characterId;if(!b.target)throw Error('请先选择角色');const r=rows.find(x=>x.code===b.code);if(!r)throw Error('请选中清单中的兑换码');if(!confirm('确认把物品 '+r.item+' × '+r.qty+' 发给角色 ID '+b.target+'？'))return}
 if(op==='toggle'&&!confirm('确认'+(b.enabled?'开启':'关闭')+'注册强制邀请码？'))return;
 if(op==='revoke'&&(!b.code||!confirm('确认作废 '+b.code+'？')))return;
 const v=await post('/api/codes',b);if(!v.ok)throw Error(v.error);
 rows=v.rows;enabled=v.enabled;draw();if(op!=='list')toast(v.generated?'已生成 '+v.generated.length+' 个码':'操作完成','ok');
 }catch(e){toast(e.message,'error')}finally{busy=false}
}
p.querySelectorAll('[data-x]').forEach(x=>x.onclick=()=>act(x.dataset.x));
document.querySelector('.nav-item[data-page="'+kind+'"]').addEventListener('click',()=>act('list'));
}
})();
