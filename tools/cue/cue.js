/* Shelfskip Cue · drawing tools and sfnt writer. No font or symbol files as input.
   Usage: node cue.js project.json dist  (Node 18+). Also runs directly in the studio. */
const Cue = (() => {
  'use strict';
  const weights = {400:'Regular',500:'Medium',600:'SemiBold',700:'Bold',800:'ExtraBold'};
  const penSize = {400:90,500:103,600:117,700:132,800:147};
  const requireThat = (ok, why) => { if (!ok) throw new Error(why) };
  const add = (a,b) => [a[0]+b[0],a[1]+b[1]], sub = (a,b) => [a[0]-b[0],a[1]-b[1]];
  const mul = (a,k) => [a[0]*k,a[1]*k], mag = p => Math.hypot(...p);
  const unit = p => mul(p,1/(mag(p)||1)), normal = t => [t[1],-t[0]];
  const lerp = (a,b,t) => add(mul(a,1-t),mul(b,t));
  function bezier(points,t) {
    while(points.length>1) points=points.slice(1).map((v,i)=>lerp(points[i],v,t));
    return points[0];
  }
  // One pen per line: a width, or F for solid ink. Paths use absolute coordinates.
  function parse(text,icon=false) {
    requireThat(typeof text==='string' && text.length<=10000,'Use at most 10,000 characters per drawing.');
    if (!text.trim()) return [];
    return text.trim().split(/\n+/).filter(s=>s.trim()).map((line,row)=>{
      const tokens=line.match(/[MLQCZF]|-?(?:\d+\.?\d*|\.\d+)|[^,\s]/g), fail=msg=>`Line ${row+1}: ${msg}`;
      let width=tokens[0]==='F' ? (tokens.shift(),0) : Number(tokens.shift());
      requireThat((width===0 && line.trimStart()[0]==='F') || (width>0 && width<=(icon?12:3)),fail('start with a positive pen width or F.'));
      const path=[]; let open=false;
      while(tokens.length) {
        const tag=tokens.shift(), count={M:1,L:1,Q:2,C:3,Z:0}[tag];
        requireThat(count!==undefined && (tag==='M'||open), fail('use M, L, Q, C or Z and give every point a pair of numbers.'));
        if(tag==='M') requireThat(!open||width!==0,fail('close fills with Z.'));
        open=tag!=='Z';
        let pts=Array.from({length:count},()=>[Number(tokens.shift()),Number(tokens.shift())]);
        requireThat(pts.flat().every(n=>Number.isFinite(n)&&Math.abs(n)<=(icon?24:2000)), fail('check the coordinates.'));
        path.push({tag,pts});
      }
      requireThat(path.length && (!open || width!==0),fail('draw a path and close fills with Z.'));
      return {width,path};
    });
  }
  const fmt=n=>Number(n.toFixed(3));
  const stringify=lines=>lines.map(({width,path})=>(width||'F')+' '+path.map(({tag,pts})=>tag+pts.flat().map(fmt).join(' ')).join(' ')).join('\n');
  const transform=(text,f,pen=1,icon=false)=>stringify(parse(text,icon).map(({width,path})=>({width:fmt(width*pen),path:path.map(({tag,pts})=>({tag,pts:pts.map(f)}))})));

  // Offset a Bézier along its local normal, fitting quadratic pieces by midpoint.
  // At tight bends split until both quarter points are within tolerance.
  function draw(data,weight,icon=false) {
    const thickness=icon?1:penSize[weight];
    requireThat(thickness,'Choose a defined weight.');
    let outlines=[],count=0, ring;
    function point(p,on=true) {
      requireThat(++count<8000,'Simplify this drawing.');
      if(on && ring.length && ring.at(-1)[2] && mag(sub(p,ring.at(-1)))<1e-6) return;
      ring.push([p[0],p[1],on]);
    }
    const start=p=>{ring=[];outlines.push(ring);point(p)};
    const q=(c,p)=>{point(c,false);point(p)};
    function curve(pts,r) {
      const diff=pts.slice(1).map((p,i)=>sub(p,pts[i]));
      const tangent=t=>unit(bezier(diff,t));
      const at=t=>add(bezier(pts,t),mul(normal(tangent(t)),r));
      const fit=(a,b,A,B,depth)=>{
        if (pts.length===2) return point(B);
        const mid=(a+b)/2, V=at(mid), C=sub(mul(V,2),lerp(A,B,.5));
        if(depth<7 && [.25,.75].some(t=>mag(sub(at(a+(b-a)*t),bezier([A,C,B],t)))>(icon?.012:.6))) {
          fit(a,mid,A,V,depth+1);fit(mid,b,V,B,depth+1);
        } else q(C,B);
      };
      return {first:at(0),last:at(1),a:tangent(0),b:tangent(1),trace:()=>fit(0,1,at(0),at(1),0)};
    }
    // Rounded join outside the bend; two overlapping shoulders inside it.
    function join(p,u,v,r) {
      const turn=Math.atan2(u[0]*v[1]-u[1]*v[0],u[0]*v[0]+u[1]*v[1]);
      const project=(a,k=1)=>add(p,mul([Math.cos(a),Math.sin(a)],r*k));
      if(turn<-.001) { point(p);point(add(p,mul(normal(v),r)));return }
      if(turn<.001) return;
      let a=Math.atan2(-u[0],u[1]);
      const n=Math.ceil(turn/(Math.PI/4)), delta=turn/n;
      for(let i=0;i<n;i++,a+=delta) q(project(a+delta/2,1/Math.cos(delta/2)),project(a+delta));
    }
    // The cut: a generous leading corner, a short flat, then a tight trailing corner.
    function cap(p,t,r) {
      const at=(x,y)=>add(p,mul(add(mul(t,x),mul(normal(t),y)),r));
      q(at(1,1),at(1,.04));point(at(1,-.56));q(at(1,-1),at(.52,-1));point(at(0,-1));
    }
    function stroke(p,parts,closed,r) {
      if(!r) { start(p);for(const pts of parts) curve(pts,0).trace();return }
      if(!parts.length) {
        const at=(x,y)=>add(p,[x*r,y*r]);start(at(0,-1));
        q(at(1,-1),at(1,0));q(at(1,1),at(0,1));q(at(-1,1),at(-1,0));q(at(-1,-1),at(0,-1));return;
      }
      if(closed && mag(sub(parts.at(-1).at(-1),p))>.00001) parts.push([parts.at(-1).at(-1),p]);
      for(const reverse of [false,true]) {
        const chain=reverse?parts.slice().reverse().map(a=>a.slice().reverse()):parts;
        const sides=chain.map(a=>curve(a,r));
        if(!reverse||closed) start(sides[0].first);
        sides.forEach((s,i)=>{
          s.trace(); const end=chain[i].at(-1), next=sides[(i+1)%sides.length];
          if(i===sides.length-1 && !closed) cap(end,s.b,r); else join(end,s.b,next.a,r);
        });
      }
    }
    for(const {width,path} of parse(data.d,icon)) {
      let origin,last,parts=[];
      const finish=closed=>{
        if(!origin)return;
        stroke(origin,parts,closed,width*thickness/2);origin=null;parts=[];
      };
      for(const {tag,pts} of path) {
        if(tag==='M'){finish(false);origin=last=pts[0]}
        else if(tag==='Z') finish(true);
        else { const seg=[last,...pts]; if(!seg.every(p=>mag(sub(p,last))<1e-6)) parts.push(seg); last=pts.at(-1) }
      }
      finish(false);
    }
    const rings=outlines;
    requireThat(rings.every(c=>c.length>=3),'A filled shape needs at least three points.');
    return rings;
  }
  const pathData=rings=>rings.map(c=>c.map(([x,y,on],i)=>`${i===0?'M':!on?'Q':!c[i-1][2]?' ':'L'}${fmt(x)} ${fmt(y)}`).join('')+'Z').join('');
  function validateEntry(key,obj,isIcon) {
    requireThat(obj && typeof obj==='object','Missing drawing.');
    if(isIcon) {
      requireThat(/^[a-z][a-z0-9-]{0,39}$/.test(key),'Use a lowercase icon ID, e.g. audio-delay.');
      requireThat(typeof obj.label==='string' && obj.label.trim() && obj.label.length<=100 && !/[\x00-\x1f]/.test(obj.label),'Give this icon a short accessible name.');
    } else {
      requireThat(key.length===1 && !/[\x00-\x1f\x7f-\x9f\ud800-\udfff\ufffe\uffff]/.test(key),'Choose one printable BMP character.');
      requireThat(Number.isInteger(obj.advance)&&obj.advance>=120&&obj.advance<=1600,'Advance must be 120 to 1600 units.');
    }
    const ink=draw(obj,800,isIcon).flat();
    requireThat(ink.length||(!isIcon&&[' ','\u00a0'].includes(key)),'The drawing is empty.');
    requireThat(ink.every(([x,y])=>isIcon? x>=0&&x<=24&&y>=0&&y<=24 : x>=-170&&x<=obj.advance+170&&y>=-290&&y<=1000),isIcon?'Ink leaves the 24 × 24 box.':'Ink leaves the font limits at 800.');
  }
  function validate(project) {
    requireThat(project?.version===1 && project.glyphs?.[' '] && project.icons,'Expected a Cue v1 project.');
    for(const group of ['glyphs','icons']) {
      const entries=Object.entries(project[group]);
      requireThat(entries.length>0 && entries.length<=2000,`Keep 1 to 2000 ${group}.`);
      for(const [key,obj] of entries) try {validateEntry(key,obj,group==='icons')} catch(e){throw Error(`${key}: ${e.message}`)}
    }
    const cells=Array.from('0123456789',s=>project.glyphs[s]?.advance);
    requireThat(cells[0]&&new Set(cells).size===1,'All ten timecode digits need the same advance.');
  }
  const escape=s=>s.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;');
  function svg(item) {
    return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" width="24" height="24" role="img" aria-label="${escape(item.label)}"><path fill="currentColor" fill-rule="nonzero" d="${pathData(draw(item,400,true))}"/></svg>`;
  }
  function android(item) {
    return `<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">\n  <path android:fillColor="#FF000000" android:pathData="${pathData(draw(item,400,true))}"/>\n</vector>`;
  }
  // Big-endian table writer. Offset and timestamp choices make the output reproducible.
  class Bytes extends Array {
    u8(n){this.push(n&255);return this}
    u16(n){return this.u8(n>>>8).u8(n)}
    u32(n){return this.u16(n>>>16).u16(n)}
    words(...values){for(const v of values)this.u16(v);return this}
    bytes(values){for(const v of values)this.u8(v);return this}
    ascii(str){for(const c of str)this.u8(c.charCodeAt(0));return this}
    pad(){while(this.length%4)this.push(0);return this}
    sum(){let s=0;for(let i=0;i<this.length;i+=4)s=(s+((this[i]<<24)|(this[i+1]<<16)|(this[i+2]<<8)|(this[i+3]|0)))>>>0;return s}
    le(n){return this.u8(n).u8(n>>>8)}
    long(n){return this.le(n).le(n>>>16)}
  }
  function search(n,k){const exp=Math.floor(Math.log2(n)),max=1<<exp;return [max*k,exp,(n-max)*k]}
  function font(project,weight) {
    const U=1000,asc=1010,desc=-280,style=weights[weight], family='Shelfskip Cue', ps='ShelfskipCue-'+style;
    requireThat(style,'Unknown weight.');
    const keys=Object.keys(project.glyphs).sort(), count=keys.length+1, codes=keys.map(k=>k.charCodeAt(0));
    const B=()=>new Bytes(), t={glyf:B(),loca:B(),hmtx:B()};
    const metrics=[];
    const missing={advance:600,d:'.65 M110 90 L490 90 L490 650 L110 650 Z\n.6 M200 475 L400 255'};
    for(const item of [missing,...keys.map(k=>project.glyphs[k])]) {
      const {advance}=item;
      const contours=draw(item,weight).map(c=>c.map(([x,y,on])=>[Math.round(x),720-Math.round(y),on]));
      const pts=contours.flat(), xs=pts.map(p=>p[0]),ys=pts.map(p=>p[1]);
      const box=pts.length?[Math.min(...xs),Math.min(...ys),Math.max(...xs),Math.max(...ys)]:[0,0,0,0];
      t.loca.u32(t.glyf.length);t.hmtx.words(advance,box[0]);
      metrics.push([...box,advance,advance-box[2],contours.length,pts.length]);
      if(!pts.length)continue;
      t.glyf.words(contours.length,...box);let end=-1;
      for(const c of contours)t.glyf.u16(end+=c.length);
      t.glyf.u16(0);
      const X=B(),Y=B();let x=0,y=0;
      pts.forEach(([a,b,on],i)=>{
        let flag=(i===0?64:0)|(on?1:0);
        function delta(n,sink,short,same){
          if(!n) flag|=same;
          else if(Math.abs(n)<256){flag|=short|(n>0?same:0);sink.u8(Math.abs(n))}
          else sink.u16(n);
        }
        delta(a-x,X,2,16);delta(b-y,Y,4,32);t.glyf.u8(flag);x=a;y=b;
      });
      t.glyf.bytes(X).bytes(Y).pad();
    }
    t.loca.u32(t.glyf.length);
    const min=i=>Math.min(...metrics.map(r=>r[i])),max=i=>Math.max(...metrics.map(r=>r[i]));
    const date=3881433600;
    t.head=B().u32(65536).u32(65536).u32(0).u32(0x5f0f3cf5).words(3,U).u32(0).u32(date).u32(0).u32(date)
      .words(min(0),min(1),max(2),max(3),weight===700?1:0,8,2,1,0);
    t.hhea=B().u32(65536).words(asc,desc,0,max(4),min(0),min(5),max(2),1,0,0,0,0,0,0,0,count);
    t.maxp=B().u32(65536).words(count,max(7),max(6),0,0,1,0,0,0,0,0,0,0,0);
    t.post=B().u32(0x30000).u32(0).words(-90,60).bytes(new Uint8Array(20));
    t.gasp=B().words(1,1,65535,10);
    // cmap format 4. One idDelta per continuous run, followed by the sentinel.
    const runs=[];codes.forEach((code,i)=>{
      if(runs.at(-1)?.end===code-1)runs.at(-1).end=code;
      else runs.push({start:code,end:code,delta:i+1-code});
    });runs.push({start:65535,end:65535,delta:1});
    const n=runs.length;
    t.cmap=B().words(0,2,0,3).u32(20).words(3,1).u32(20).words(4,16+8*n,0,2*n,...search(n,2),
      ...runs.map(r=>r.end),0,...runs.map(r=>r.start),...runs.map(r=>r.delta),...runs.map(()=>0));
    const linked=weight===400||weight===700;
    const names={1:linked?family:`${family} ${style}`,2:weight===700?'Bold':'Regular',3:`1.000;SHSK;${ps}`,4:family+' '+style,5:'Version 1.000',6:ps,16:family,17:style};
    const strings=B(), size=Object.keys(names).length;t.name=B().words(0,size,6+12*size);
    for(const [id,s] of Object.entries(names)){
      t.name.words(3,1,1033,Number(id),s.length*2,strings.length);
      for(const ch of s)strings.u16(ch.charCodeAt(0));
    }
    t.name.bytes(strings);
    const avg=Math.round(metrics.reduce((v,m)=>v+m[4],0)/count), half=Math.round(penSize[weight]/2);
    t['OS/2']=B().words(4,avg,weight,5,0,650,600,0,75,650,600,0,350,56,283,0)
      .bytes([2,11,Math.floor(weight/100)+1,3,2,2,2,2,2,4]).u32(15).u32(0).u32(0).u32(0).ascii('SHSK')
      .words(128|(weight===700?32:weight===400?64:0),codes[0],codes.at(-1),asc,desc,0,asc,-desc)
      .u32(1).u32(0).words(475+half,650+half,0,32,1);
    const tags=Object.keys(t).sort(), out=B().u32(65536).words(tags.length,...search(tags.length,16));
    let offset=12+16*tags.length, check;
    for(const tag of tags){
      out.ascii(tag).u32(t[tag].sum()).u32(offset).u32(t[tag].length);
      if(tag==='head')check=offset+8;offset+=t[tag].pad().length;
    }
    for(const tag of tags)out.bytes(t[tag]);
    const result=new Uint8Array(out);new DataView(result.buffer).setUint32(check,(0xb1b0afba-out.sum())>>>0);
    return result;
  }
  const enc=new TextEncoder();
  function zip(files) {
    const local=new Bytes(), central=new Bytes();
    for(const [name,payload] of Object.entries(files)) {
      const data=typeof payload==='string'?enc.encode(payload):payload;
      let crc=-1;
      for(const v of data){crc^=v;for(let i=0;i<8;i++)crc=(crc>>>1)^((crc&1)?0xedb88320:0)}
      const key=enc.encode(name), header=new Bytes().le(20).le(2048).le(0).le(0).le(33).long(~crc).long(data.length).long(data.length).le(key.length).le(0);
      central.long(0x02014b50).le(20).bytes(header).le(0).le(0).le(0).long(0).long(local.length).bytes(key);
      local.long(0x04034b50).bytes(header).bytes(key).bytes(data);
    }
    const count=Object.keys(files).length, offset=local.length;
    return new Uint8Array(local.bytes(central).long(0x06054b50).le(0).le(0).le(count).le(count).long(central.length).long(offset).le(0));
  }
  function exportsFor(project) {
    validate(project);
    const out={};let css='';
    for(const [w,style] of Object.entries(weights)) {
      const file=`fonts/ShelfskipCue-${style}.ttf`;out[file]=font(project,+w);
      css+=`@font-face{font-family:'Shelfskip Cue';font-weight:${w};font-display:swap;src:url('${file}') format('truetype')}\n`;
    }
    out['cue.css']=css+`.cue{font-family:'Shelfskip Cue',system-ui,sans-serif;font-variant-numeric:tabular-nums;line-height:1.4}\n`;
    for(const [slug,obj] of Object.entries(project.icons)){
      out[`svg/${slug}.svg`]=svg(obj);out[`drawable/cue_${slug.replaceAll('-','_')}.xml`]=android(obj);
    }
    out['labels.json']=JSON.stringify(Object.fromEntries(Object.entries(project.icons).map(([s,v])=>[s,v.label])),null,2);
    return out;
  }
  return {weights,parse,stringify,transform,validate,validateEntry,draw,pathData,svg,android,font,zip,exportsFor};
})();
if(typeof module!=='undefined' && module.exports) {
  module.exports=Cue;
  if(require.main===module) {
    const fs=require('node:fs'),path=require('node:path');
    const [source='project.json',dest='dist']=process.argv.slice(2);
    const project=JSON.parse(fs.readFileSync(source,'utf8'));
    const files=Cue.exportsFor(project);
    if(fs.existsSync(dest)&&fs.readdirSync(dest).length)throw Error('Choose a fresh output folder to avoid stale icons.');
    for(const [key,bytes] of Object.entries(files)){
      const file=path.join(dest,key);fs.mkdirSync(path.dirname(file),{recursive:true});fs.writeFileSync(file,bytes);
    }
    console.log(`${Object.keys(project.glyphs).length} characters, ${Object.keys(project.icons).length} icons → ${dest}`);
  }
}
