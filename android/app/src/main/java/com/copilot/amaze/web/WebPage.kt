package com.copilot.amaze.web

/** The phone pages: plain HTML, CSS and JavaScript, no external files. */
object WebPage {
    private const val STYLE = """
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
:root{--bg:#F2F4F7;--surface:#FFFFFF;--line:#E4E7EC;--ink:#0B1220;--ink2:#475467;--ink3:#667085;--stale:#98A2B3;
--accent:#0F766E;--good:#067647;--goodT:#E7F6EC;--warn:#F79009;--warnT:#FFF6E5;--warnText:#93370D;--crit:#D92D20;--critT:#FEECEB;--critText:#C4320A;--info:#175CD3;--infoT:#EAF2FF}
@media (prefers-color-scheme:dark){:root{--bg:#0C1117;--surface:#141B24;--line:#222C38;--ink:#E6EAF0;--ink2:#A9B4C2;--ink3:#8592A3;--stale:#556170;
--accent:#2DD4BF;--good:#47CD89;--goodT:#0F2A1D;--warn:#FDB022;--warnT:#2E2410;--warnText:#FDB022;--crit:#F04438;--critT:#331716;--critText:#F97066;--info:#53B1FD;--infoT:#0F2238}}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--ink);font:16px/1.4 system-ui,-apple-system,Roboto,sans-serif;font-variant-numeric:tabular-nums}
main{max-width:760px;margin:0 auto;padding:16px}h1{font-size:22px;margin:4px 0 12px}h2{font-size:18px;margin:0 0 10px}
.card{background:var(--surface);border:1px solid var(--line);border-radius:16px;padding:16px;margin-bottom:12px}
.grid{display:grid;grid-template-columns:repeat(3,1fr);gap:10px}.tile .l{font-size:12px;letter-spacing:.08em;text-transform:uppercase;color:var(--ink3)}
.tile .v{font-size:26px;font-weight:700}.tile .u{font-size:13px;color:var(--ink3);margin-left:3px;font-weight:500}
.dash{color:var(--stale)}.muted{color:var(--ink3);font-size:14px}
.chip{display:inline-block;padding:4px 10px;border-radius:99px;font-size:13px;font-weight:600;margin:2px 4px 2px 0}
.good{background:var(--goodT);color:var(--good)}.warn{background:var(--warnT);color:var(--warnText)}.crit{background:var(--critT);color:var(--critText)}.info{background:var(--infoT);color:var(--info)}.neutral{background:var(--bg);color:var(--ink2)}
table{width:100%;border-collapse:collapse;font-size:14px}td,th{padding:7px 4px;border-bottom:1px solid var(--line);text-align:right}td:first-child,th:first-child{text-align:left}th{color:var(--ink3);font-weight:500;font-size:12px}
a.btn{display:inline-block;padding:10px 14px;border-radius:12px;border:1.5px solid var(--line);color:var(--ink);text-decoration:none;margin:4px 6px 4px 0;font-weight:600}
#status{padding:10px 14px;border-radius:12px;margin-bottom:12px;font-weight:600}
input{font-size:28px;padding:10px;width:150px;border-radius:12px;border:1.5px solid var(--line);background:var(--surface);color:var(--ink);letter-spacing:.3em;text-align:center}
button{font-size:18px;padding:12px 22px;border-radius:12px;border:0;background:var(--accent);color:#fff;font-weight:600;margin-left:8px}
@media (max-width:420px){.grid{grid-template-columns:repeat(2,1fr)}}
</style>"""

    fun login(error: String?): String = """<!doctype html><html><head><meta charset="utf-8"><title>Amaze Co-Pilot</title>$STYLE</head>
<body><main><h1>Amaze Co-Pilot</h1><div class="card"><h2>Enter the PIN</h2>
<p class="muted">Shown on the head unit in Settings → Phone access.</p>
<form method="post" action="/login"><input name="pin" inputmode="numeric" maxlength="4" autocomplete="off" autofocus><button>Open</button></form>
${if (error != null) "<p class=\"chip crit\">$error</p>" else ""}</div></main></body></html>"""

    const val MAIN = """<!doctype html><html><head><meta charset="utf-8"><title>Amaze Co-Pilot</title>""" + STYLE + """</head>
<body><main><h1>Amaze Co-Pilot</h1>
<div id="status" class="neutral">Loading…</div>
<div class="card"><h2>Now</h2><div class="grid" id="live"></div></div>
<div class="card"><h2 id="triph">This trip</h2><div class="grid" id="trip"></div><div id="tripchips" style="margin-top:10px"></div></div>
<div class="card"><h2>Recent drives</h2><div id="hist"></div><p><a class="btn" href="/trips.csv">Download all drives (CSV)</a></p></div>
<div class="card"><h2>Fill-ups</h2><div id="fills"></div><p><a class="btn" href="/fills.csv">Download fill-ups (CSV)</a></p></div>
<div class="card"><h2>Health</h2><div id="health"></div><p><a class="btn" href="/report.txt">Download mechanic report</a></p></div>
<div class="card"><h2>Recent alerts</h2><div id="alerts"></div></div>
<div class="card"><h2>Drive logs</h2><div id="logs"></div></div>
<p class="muted">The page stays readable after the car is switched off: keep this tab open. Downloads work only while the head unit is on.</p>
</main>
<script>
const D='--';
const f1=v=>v==null?D:v.toFixed(1), f0=v=>v==null?D:Math.round(v).toLocaleString('en-IN'), rs=v=>v==null?'₹'+D:'₹'+Math.round(v).toLocaleString('en-IN');
const dur=s=>{if(s==null)return D;s=Math.round(s);const h=Math.floor(s/3600),m=Math.floor(s%3600/60);return h?h+' h '+m+' min':m?m+' min':s+' s'};
const dt=ms=>new Date(ms).toLocaleString('en-IN',{day:'numeric',month:'short',hour:'2-digit',minute:'2-digit',hour12:false});
const esc=s=>String(s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const tile=(l,v,u)=>'<div class="tile"><div class="l">'+l+'</div><div class="v'+(v===D||v==='₹'+D?' dash':'')+'">'+v+(u?'<span class="u">'+u+'</span>':'')+'</div></div>';
const gear=g=>g==null||g===0?'–':g===-1?'N':g;
function render(d,fresh){
 const st=document.getElementById('status');
 if(!fresh){st.className='warn';st.textContent='Head unit not reachable — showing data from '+dt(d.wall)+'.';}
 else if(d.demo){st.className='info';st.textContent='Demo drive playing on the head unit.';}
 else if(d.esp){st.className='good';st.textContent=d.obd?'Car on · live data':'ESP32 connected · waiting for engine data';}
 else{st.className='neutral';st.textContent='Head unit on · ESP32 not connected';}
 const L=fresh?d.live:{};
 document.getElementById('live').innerHTML=tile('Gear',L.gear!=null?gear(L.gear):D)+tile('Speed',f0(L.spd),'km/h')+tile('Coolant',f0(L.ect),'°C')
  +tile('Economy',L.cut?'CUT':f1(L.kml),'km/L')+tile('Battery',f1(L.batt),'V')+tile('Grade',L.grade==null?D:(L.grade>0?'+':'')+L.grade.toFixed(1),'°');
 const T=d.trip;
 document.getElementById('triph').textContent=T.ended?'Last drive · '+dt(T.start)+' to '+new Date(T.ended).toLocaleTimeString('en-IN',{hour:'2-digit',minute:'2-digit',hour12:false}):'This trip';
 document.getElementById('trip').innerHTML=tile('Distance',f1(T.km),'km')+tile('Fuel',T.l==null?D:T.l.toFixed(2),'L')+tile('Cost',rs(T.rs))
  +tile('Average',f1(T.avg),'km/L')+tile('Duration',dur(T.seconds))+tile('Idle',dur(T.idleS))+(T.ended?tile('Fuel cut',f0(T.cutPct),'%'):tile('Zero fuel',f1(T.cutKm),'km'))
  +tile('Max coolant',f0(T.maxEct),'°C')+tile('Since fill',f1(T.fuelSinceFill),'L');
 const c=(n,l)=>'<span class="chip '+(n>0?'warn':'neutral')+'">'+l+' '+n+'</span>';
 document.getElementById('tripchips').innerHTML=c(T.lugging,'Lugging')+c(T.harshAccel,'Harsh accel')+c(T.harshBrake,'Harsh braking')
  +'<span class="chip neutral">Idle today '+dur(T.todayIdleS)+' · '+rs(T.todayIdleRs)+'</span>';
 document.getElementById('hist').innerHTML=d.history.length?'<table><tr><th>Start</th><th>km</th><th>₹</th><th>km/L</th><th>Time</th><th>Idle</th></tr>'
  +d.history.map(r=>'<tr><td>'+dt(r.start)+'</td><td>'+f1(r.km)+'</td><td>'+rs(r.rs)+'</td><td>'+f1(r.kml)+'</td><td>'+dur(r.dur)+'</td><td>'+dur(r.idleS)+'</td></tr>').join('')+'</table>'
  :'<p class="muted">Finished drives appear here.</p>';
 document.getElementById('fills').innerHTML=d.fills.length?'<table><tr><th>Date</th><th>Litres</th><th>₹/L</th><th>km</th><th>Real km/L</th></tr>'
  +d.fills.map(f=>'<tr><td>'+dt(f.wall)+(f.full?' · full':'')+'</td><td>'+f1(f.litres)+'</td><td>'+f1(f.price)+'</td><td>'+f0(f.km)+'</td><td>'+f1(f.realKml)+'</td></tr>').join('')+'</table>'
  :'<p class="muted">Record fill-ups on the head unit (Trip → Record a fill-up).</p>';
 const H=d.health;let h='';
 if(!H.dtcRead)h+='<p class="muted">Engine codes not read yet.</p>';
 else if(!H.stored.length&&!H.pending.length)h+='<span class="chip good">No engine codes</span>';
 (H.stored||[]).forEach(x=>h+='<p><span class="chip crit">'+esc(x.code)+'</span>'+esc(x.text)+'</p>');
 (H.pending||[]).forEach(x=>h+='<p><span class="chip warn">'+esc(x.code)+'</span>'+esc(x.text)+' (pending)</p>');
 h+='<div class="grid" style="margin-top:10px">'+tile('Battery',f1(H.battery),'V')+tile('Last start',f1(H.crankMin),'V min')
  +tile('Trim cruise',H.trimCruise==null?D:(H.trimCruise>0?'+':'')+H.trimCruise.toFixed(1),'%');
 if(H.lifetime){const l=H.lifetime;h+=tile('Total',f0(l.totalKm),'km')+tile('Engine',f0(l.engH),'h')+tile('Cold starts',f0(l.coldStarts));}
 h+='</div>';
 if(H.misfire&&H.misfire.length)h+='<p class="muted">Misfires this drive / average: '+H.misfire.map(m=>'cyl '+m.n+' '+f0(m.cur)+'/'+f0(m.avg)).join(' · ')+'</p>';
 document.getElementById('health').innerHTML=h;
 document.getElementById('alerts').innerHTML=d.alerts.length?d.alerts.map(a=>'<p><span class="chip '+(a.prio==1?'crit':a.prio==2?'warn':'info')+'">'
  +new Date(a.wall).toLocaleTimeString('en-IN',{hour:'2-digit',minute:'2-digit',hour12:false})+'</span>'+esc(a.msg)+'</p>').join(''):'<p class="muted">No alerts this session.</p>';
 document.getElementById('logs').innerHTML=d.logs.length?d.logs.map(l=>'<a class="btn" href="/logs/'+encodeURIComponent(l.name)+'">'+esc(l.name)+' · '+(l.size/1048576).toFixed(1)+' MB</a>').join('')
  :'<p class="muted">No logs yet (Settings → Drive logs on the head unit).</p>';
}
async function tick(){
 try{const r=await fetch('/api/all',{cache:'no-store'});
  if(r.status==401){location.reload();return}
  const d=await r.json();localStorage.setItem('cp_last',JSON.stringify(d));render(d,true);
 }catch(e){const s=localStorage.getItem('cp_last');if(s)render(JSON.parse(s),false);else{const st=document.getElementById('status');st.className='warn';st.textContent='Head unit not reachable.'}}
}
const s0=localStorage.getItem('cp_last');if(s0)render(JSON.parse(s0),false);
tick();setInterval(tick,3000);
</script></body></html>"""
}
