// Emit an offline, read-only proof. It exercises the exported font files through the browser.
const {weights}=require('./cue.js');
const esc=s=>s.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;');
module.exports=function specimen(project,files){
  const keys=Object.keys(project.glyphs).sort(), icons=Object.keys(project.icons);
  const fontCSS=Object.entries(weights).map(([w,n])=>`@font-face{font-family:Cue;font-weight:${w};src:url(data:font/ttf;base64,${Buffer.from(files['fonts/ShelfskipCue-'+n+'.ttf']).toString('base64')})}`).join('\n');
  const ico=k=>files[`svg/${k}.svg`]||'';
  const iconSet=ss=>ss.split(' ').map(ico).join('');
  const clock=n=>`${n>=3600?Math.floor(n/3600)+':':''}${String(Math.floor(n/60)%60).padStart(n>=3600?2:1,'0')}:${String(n%60).padStart(2,'0')}`;
  const ramp=[1,1.5,2].map(s=>`<div class="screen" data-scale="${s}" style="--s:${s}">
    <div class="tv"><strong>Inside Orion</strong><div class="track"></div>
      <div class="row readout"><span>18:00</span><small>Ends 8:42 pm</small><span>31:00 left</span></div>
      <div class="row tvkeys">${ico('skip-previous')}<span class="focus">${ico('pause')}</span>${ico('skip-next')}<span>${ico('audio')}English</span><span>${ico('subtitles')}Off</span>${iconSet('chapters stats settings close-player')}</div></div>
    <div class="desk"><div>Desktop · ${100*s}%</div><b>Continue Watching</b><div class="row">${ico('movies')}<span>Low Tide</span><span>1:11:40</span></div><div class="row">${ico('shows')}<span>The Pass</span><span>9:10</span></div></div>
    <div class="phone"><div>Phone · ${100*s}%</div><b>Audio &amp; subtitles</b><div class="row">${ico('audio')}English · 5.1</div><div class="row">${ico('subtitles')}Off</div><div class="row phonekeys">${iconSet('skip-previous back-10 play forward-30 skip-next')}</div></div>
  </div>`).join('');
  const hasDelay=Object.hasOwn(project.glyphs,'±')&&icons.includes('audio-delay');
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Shelfskip Cue · proof</title>
  <style>${fontCSS}
  *{box-sizing:border-box}body{margin:0;background:#10121a;color:#f5f4ff;font:16px/1.45 Cue,system-ui,sans-serif;font-synthesis:none}main{width:min(100%,1020px);margin:auto;padding:18px 24px 60px}h1,h2,p{margin:0 0 12px}h1{font-size:clamp(38px,6vw,72px);line-height:1.15}h2{font-size:26px;margin-top:32px}small,.note{font:13px/1.45 system-ui;color:#bdc4dd}svg{display:block;flex:none}.row,.row span{display:flex;align-items:center;gap:10px}.row{flex-wrap:wrap}.delay{margin:20px 0 8px;display:flex;align-items:center;gap:20px;flex-wrap:wrap}.delay b{font-size:clamp(24px,4.1vw,48px);font-weight:600}.delay svg{width:54px;height:54px}.delay em{font-style:normal;color:#c6d2ff}.count{color:#c6d2ff;font-size:17px}.delaybox{padding:20px clamp(16px,4vw,40px);border-radius:26px;background:#242944;margin-top:18px}.delaybox p{margin-bottom:0}.sample{font-size:clamp(16px,2.65vw,28px);margin-top:6px}.sample span{color:#adbcff;display:inline-block;width:3em}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(103px,1fr));gap:22px 4px}.cell{text-align:center;min-width:0;overflow-wrap:anywhere}.cell div{display:flex;gap:10px;align-items:center;justify-content:center;margin-bottom:5px}.cell svg:nth-child(1){width:18px;height:18px}.cell svg:nth-child(2){width:32px;height:32px}.cell small{font-size:11px}.chars{font-size:30px;overflow-wrap:anywhere;line-height:1.7;letter-spacing:.14em}.screen{display:flex;align-items:flex-start;gap:16px;flex-wrap:wrap;margin:24px 0}.tv{aspect-ratio:16/9;width:100%;max-width:767px;container-type:inline-size;display:flex;flex-direction:column;justify-content:flex-end;background:radial-gradient(90% 85% at 74% 20%,#586787,#252c45 52%,#171923);padding:2.2% 4%;border-radius:16px}.tv strong{font-size:calc(3.8cqw * var(--s));line-height:1.4}.track{height:.65cqw;margin:2cqw 0 .75cqw;border-radius:100px;background:linear-gradient(90deg,#c5ccff 36.73%,#61688a 36.73%)}.readout{font-size:calc(1.6cqw * var(--s));font-weight:600;gap:1cqw}.readout small{font:500 calc(1.37cqw * var(--s))/1.4 Cue;margin-left:auto}.tvkeys{font-size:calc(1.56cqw * var(--s));font-weight:600;justify-content:space-between;gap:.3cqw;margin-top:1.4cqw}.tvkeys svg{width:2.55cqw;height:2.55cqw}.tvkeys .focus{background:#c5ccff;color:#16182c;border-radius:4cqw;padding:1cqw 1.7cqw}.focus svg{width:3.5cqw;height:3.5cqw}.tvkeys span{gap:.8cqw}.desk,.phone{width:min(100%,320px);background:#23283a;padding:16px;border-radius:17px;font-size:calc(var(--s)*14px);line-height:1.45;overflow-wrap:anywhere}.desk{font-size:calc(var(--s)*13px)}.desk>div:first-child,.phone>div:first-child{font-size:calc(var(--s)*12px);color:#b4bffa;margin-bottom:8px}.desk span:last-child{margin-left:auto}.screen .desk svg{height:18px;width:18px}.phone .row,.desk .row{margin-top:10px}.phonekeys{justify-content:space-between}.phonekeys svg:nth-child(3){box-sizing:content-box;padding:9px 13px;background:#bec8ff;color:#101531;border-radius:50px}.ops{display:flex;gap:16px;align-items:center;flex-wrap:wrap}.ops svg{width:28px;height:28px}.ops svg:nth-child(3){width:38px;height:38px;color:#bec8ff}.mix{font-size:24px}.fail{color:#ffaeab}output{font-family:monospace;display:block;overflow-wrap:anywhere;font-size:12px} @media(max-width:450px){main{padding:18px 12px}.delay{gap:12px}.delay svg{height:35px;width:35px}}
  .tv{padding:0;overflow:hidden;background:linear-gradient(0deg,#0a0d19 1%,#0b0e1edb 27%,#0b0e1e1a 70%),url(data:image/webp;base64,${require('fs').readFileSync(require('path').join(__dirname,'backdrop.webp'),'base64')}) center 39%/cover}
  .tv>*{margin-left:5%;margin-right:5%}.tv .tvkeys{margin-bottom:2.8125cqw}.tv strong{font-size:calc(3.75cqw * var(--s));font-weight:800}.readout,.tvkeys{font-size:calc(1.45833cqw * var(--s))}.readout small{font-size:calc(1.25cqw * var(--s))}.tvkeys svg{width:2.29167cqw;height:2.29167cqw}.tvkeys .focus svg{width:3.3333cqw;height:3.3333cqw}
  .phonekeys svg{width:22px;height:22px}.phonekeys svg:nth-child(3){width:32px;height:32px}.tv .readout,.tv .tvkeys{flex-wrap:nowrap}output[hidden]{display:none}
  </style></head><body><main>
  <h1>Shelfskip Cue</h1><div class="count">${keys.length} characters · ${icons.length} icons · ${Object.keys(weights).length} weights</div>
  <section class="delaybox"><p class="note">${hasDelay?'After · Cue includes both drawings':'Before · no matching Cue drawings'}</p>
  <div class="delay">${ico('audio-delay')}<b>Audio delay</b><b id="delay">${hasDelay?'±100 ms':'100 ms'}</b></div>
  <p>${hasDelay?'± is in the font. The icon uses the same pen as Audio.':'Missing: ± (U+00B1) and the Audio delay icon.'}</p></section>
  <h2>Continue Watching</h2><div class="ops">${iconSet('skip-previous back-10 pause forward-30 skip-next audio subtitles chapters settings')}</div>
  ${Object.keys(weights).map(w=>`<div class="sample" style="font-weight:${w}"><span>${w}</span>Low Tide &nbsp; 1:11:40 &nbsp; 40:20 left</div>`).join('')}
  <h2>Timecodes</h2><div class="mix">${[0,329,599,600,3599,3600,4300].map(clock).join(' &nbsp; ')}</div>
  <p class="note">The number of columns changes at 10:00 and 1:00:00. Equal-length readouts use the same space.</p>
  <h2>Viewing distance and scale</h2><p class="note">Example layouts, not device captures. A 55″ 16:9 TV at 3 m subtends 23°. At 50 cm, a 203 mm wide picture matches that angle. The frame uses up to 767 CSS px, assuming 96 px/in. Measure the frame on your display before comparing. The 960 × 540 reference has 5% safe margins. Linear scales, not Android’s nonlinear scaling.</p>
  ${ramp}
  <h2>Script fallback</h2><p class="mix">Français · Español · <bdi lang="ja">日本語</bdi> · <bdi lang="ar" dir="rtl">العربية</bdi> · <bdi lang="ru">Русский</bdi></p><p class="note">Cue supplies the Latin examples. Other scripts depend on installed fonts.</p>
  <h2>Characters</h2><div class="chars" id="characters">${keys.map(ch=>`<span>${esc(ch)}</span>`).join('')}</div>
  <h2>Icons at 18 and 32 px</h2><div class="grid">${icons.map(k=>`<div class="cell" id="icon-${k}"><div>${ico(k)}${ico(k)}</div><small>${k}</small></div>`).join('')}</div>
  <h2>Renderer</h2><output id="report">Rendering…</output>
  </main><script>(${probe.toString()})(${JSON.stringify(Object.keys(weights))})</script></body></html>`;
};
async function probe(weights){
  const report=document.getElementById('report'), chars=[...document.getElementById('characters').textContent].filter(c=>c.trim());
  const canvas=document.createElement('canvas');canvas.width=80;canvas.height=60;
  const c=canvas.getContext('2d',{willReadFrequently:true});
  function ink(){const px=c.getImageData(0,0,80,60).data;for(let i=3;i<px.length;i+=4)if(px[i]>50)return true;return false}
  try{
    const widths={}, failures=[];let rendered=0;
    for(const w of weights){
      const list=await document.fonts.load(w+' 24px Cue','Hello');
      if(list.length!==1||list[0].status!=='loaded')throw Error('Font not loaded: '+w);
      c.font=w+' 24px Cue';
      for(const v of chars){c.clearRect(0,0,80,60);c.fillText(v,10,35);if(!ink())failures.push('empty '+v+' '+w);else rendered++}
      for(const size of [12,14,22,28]){
        c.font=w+' '+size+'px Cue';
        const vals=['1:11:11','8:28:08','1:59:59'].map(s=>c.measureText(s).width);
        if(Math.max(...vals)-Math.min(...vals)>.01)failures.push('unstable clock '+w+'/'+size);
        if(size===22)widths[w]=vals[0];
      }
    }
    let rasterized=0;
    for(const svg of document.querySelectorAll('.cell svg')){
      const image=new Image(), n=svg.clientWidth;
      image.src='data:image/svg+xml;charset=utf-8,'+encodeURIComponent(new XMLSerializer().serializeToString(svg));
      await image.decode();c.clearRect(0,0,80,60);c.drawImage(image,0,0,n,n);
      if(!ink())failures.push('empty '+svg.getAttribute('aria-label'));else rasterized++;
    }
    for(const el of document.querySelectorAll('.row,.phone,.desk,.tv'))if(el.scrollWidth>el.clientWidth+1)failures.push('overflow '+el.className);
    report.textContent=JSON.stringify({rendered,rasterized,widths,failures});report.dataset.ready=failures.length?'fail':'pass';
  }catch(e){report.textContent=String(e);report.dataset.ready='fail'}
}
