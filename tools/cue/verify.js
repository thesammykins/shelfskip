#!/usr/bin/env node
// Re-read character coverage, actual advances and checksums. Optionally exercise Chromium too.
'use strict';
const fs=require('node:fs'),path=require('node:path'),{execFileSync}=require('node:child_process'),{pathToFileURL}=require('node:url');
const assert=require('node:assert/strict'), Cue=require('./cue.js');
const dir=process.argv[2];
const file=k=>fs.readFileSync(path.join(dir,k));
function run(){
  const p=JSON.parse(file('project.json'));Cue.validate(p);
  const expected=Cue.exportsFor(p);
  for(const [name,data] of Object.entries(expected))assert(file(name).equals(Buffer.from(data)),`Stale export: ${name}`);
  assert.equal(file('specimen.html').toString()===require('./specimen.js')(p,expected),true,'Stale proof');
  const chars=Object.keys(p.glyphs), icons=Object.keys(p.icons),digits='0123456789';
  const shapes=new Set(icons.map(k=>file('svg/'+k+'.svg').toString().split(' d="')[1]));
  assert.equal(shapes.size,icons.length,'Icons must be distinct');
  const clocks={};
  for(const [w,style] of Object.entries(Cue.weights)){
    const bytes=file(`fonts/ShelfskipCue-${style}.ttf`), u=i=>bytes.readUInt16BE(i), long=i=>bytes.readUInt32BE(i);
    let sum=0;for(let i=0;i<bytes.length;i+=4)sum=(sum+long(i))>>>0;
    assert.equal(sum,0xb1b0afba);assert.equal(long(0),65536);
    const t={};for(let i=0;i<u(4);i++)t[bytes.toString('ascii',12+i*16,16+i*16)]=long(20+i*16);
    assert.equal(u(t['OS/2']+4),Number(w));assert.equal(u(t.maxp+4),chars.length+1);
    const cm=t.cmap+long(t.cmap+8), n=u(cm+6)/2;assert.equal(u(cm),4);
    const ids=new Map();
    for(let j=0;j<n-1;j++){
      const end=u(cm+14+2*j), start=u(cm+16+2*n+2*j),delta=u(cm+16+4*n+2*j);
      for(let cp=start;cp<=end;cp++)ids.set(String.fromCharCode(cp),(cp+delta)&65535);
    }
    assert.equal(ids.size,chars.length);assert.equal(new Set(ids.values()).size,ids.size);
    for(const ch of chars){
      const id=ids.get(ch);assert(id>0&&id<=ids.size,`Missing: ${ch}`);
      if(ch.trim())assert(long(t.loca+4*(id+1))>long(t.loca+4*id),`Blank: ${ch}`);
      assert.equal(u(t.hmtx+id*4),p.glyphs[ch].advance);
    }
    const widths=Array.from(digits,ch=>u(t.hmtx+ids.get(ch)*4));assert.equal(new Set(widths).size,1);clocks[w]=widths[0];
  }
  const report={characters:chars.length,icons:icons.length,digitAdvances:clocks};
  if(process.argv.includes('--render')){
    const call=(...args)=>execFileSync('agent-browser',['--session','cue'+process.pid,...args],{encoding:'utf8',timeout:30000});
    try{
      call('open',pathToFileURL(path.resolve(dir,'specimen.html')).href);call('set','viewport','1280','800','2');
      call('wait','#report[data-ready]');const result=call('get','text','#report').trim();
      report.browser=JSON.parse(result);assert.deepEqual(report.browser.failures,[]);
      assert.equal(report.browser.rendered,chars.filter(c=>c.trim()).length*Object.keys(Cue.weights).length);
      assert.equal(report.browser.rasterized,2*icons.length);
    }finally{call('close')}
  }
  return report;
}
try{console.log(JSON.stringify(run()))}catch(e){console.error(JSON.stringify({error:e.message.slice(0,600)}));process.exitCode=1}
