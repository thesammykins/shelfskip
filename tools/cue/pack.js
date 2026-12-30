#!/usr/bin/env node
'use strict';
const fs=require('node:fs'),path=require('node:path'),{execFileSync}=require('node:child_process');
const {gzipSync}=require('node:zlib'), Cue=require('./cue.js');
const [dir,dest,...args]=process.argv.slice(2),small=args.includes('--small');
if(!dir||!dest)throw Error('node pack.js BUILD_DIR FRESH_PUBLICATION_DIR [--small] [CARD_LABEL ...]');
const file=k=>fs.readFileSync(path.join(__dirname,k)),text=k=>file(k).toString();
const built=k=>fs.readFileSync(path.join(dir,k)), image=k=>'data:image/webp;base64,'+file(k+'.webp').toString('base64');
const write=(k,v)=>fs.writeFileSync(path.join(dest,k),v,{flag:'wx'});
// Scope only the inline vote. The portable studio always retains every card.
const labels=args.filter(s=>s!=='--small'),source=text('review.html');
for(const label of labels)if(!source.includes(`<template data-label="${label}"`))throw Error('Unknown review card: '+label);
const template=source.replace(/<template data-label="([^"]+)"[\s\S]*?<\/template>/g,(card,label)=>!labels.length||labels.includes(label)?card:'');
execFileSync(process.execPath,[path.join(__dirname,'verify.js'),dir]);
fs.mkdirSync(dest);
const project=JSON.parse(built('project.json'));
const src=['README.md','studio.js','delay.json','cue.js','letters.js','symbols.js','specimen.js','verify.js','pack.js','review.html','proof.html'];
const files=Object.fromEntries([...src,'backdrop.webp','centre.webp','planets.webp'].map(k=>[k,file(k)]));
for(const k of ['project.json','specimen.html',...Object.keys(Cue.exportsFor(project))])files['out/'+k]=built(k);
const zip=Cue.zip(files);write('cue.zip',zip);
const payload=gzipSync(zip,{level:9}).toString('base64');
const index=[];let blocks='';
for(const k of [...src,'out/project.json']){
 const source=files[k].toString().replaceAll('</script','<\\/script');
 const start=blocks.split('\n').length+1;const end=start+source.trimEnd().split('\n').length-1;
 blocks+=`<script type="text/plain" data-cue-source="${k}">\n${source.trimEnd()}\n</script>\n`;
 index.push([k,start,end]);
}
const header=`<!-- Shelfskip Cue | Agent entry | Read index.html lines 1 to 30 first.
The page is an offline proof. Humans can only annotate generated work or flag changes.
This file contains all editable sources, CLI, five TTFs, SVG, VectorDrawable, labels and specimens.
From a saved index.html in an empty scratch directory, recover the exact agent ZIP (Node 18+):
node -e 'const s=require("fs").readFileSync("index.html","utf8").split("CUE_ARCHIVE_BEGIN\\n").at(-1).split("\\nCUE_ARCHIVE_END")[0];require("fs").writeFileSync("cue.zip",require("zlib").gunzipSync(Buffer.from(s,"base64")),{flag:"wx"})'
unzip -q cue.zip -d cue
node cue/studio.js build rebuilt --source cue/out/project.json
node cue/verify.js rebuilt --render
Read cue/README.md for the patch grammar, before/after example and packaging.
The ZIP is embedded, independent of the original checkout and any temporary URL.
When only the artifact tool is available, read the plain source lines below (path index.html).
Restore <\\/script to </script in text files. For a compiler-only build use cue.js and out/project.json:
node cue.js out/project.json exports
The full bundle also contains the three demo images and the proof generator.
Source ranges (1-based, inclusive):\n`;
const base=header.split('\n').length-1+index.length+2;
const front=header+index.map(([k,a,b])=>`${k}: ${a+base} to ${b+base}`).join('\n')+'\n-->\n'+blocks;
const bridge=template.slice(template.indexOf('function viaParent'),template.lastIndexOf('\ndraw();'));
const feedback=text('proof.html').replace('url(ORION)',`url(${image('backdrop')})`).replace('/*BRIDGE*/',()=>bridge);
const html=built('specimen.html').toString();
const lead=html.match(/<h1>.*?<\/h1><div class="count">.*?<\/div>/)[0];
const actions=html.match(/<div class="ops">.*?<\/div>/)[0];
const example=html.match(/<section class="delaybox">[\s\S]*?<\/section>/)[0];
const insert=example.replace(/<p class="note">.*?<\/p>/,'<p>Before · 100 ms</p>').replace(/<p>± is.*?<\/p>/,'<p>After · Cue now supplies ± and the Audio delay icon.</p>');
const page=html.replace(actions,'').replace(`  ${example}\n`,'').replace(lead,()=>`<div class="hero">${lead}${actions}</div>`)
 .replace('<h2>Characters</h2>',()=>`<h2>Audio delay example</h2>${insert}<h2>Characters</h2>`)
 .replace('<h2>Renderer</h2>','<p id="proofRefs">Shelfskip demo artwork: NASA/JPL. Labels from Home and the player dock.</p>').replace('<output id="report">','<output id="report" hidden>')
 .replace('</body>',()=>`${feedback}\n<script type="application/octet-stream" id="cue-package">\nCUE_ARCHIVE_BEGIN\n${payload.match(/.{1,256}/g).join('\n')}\nCUE_ARCHIVE_END\n</script></body>`)
 .replace('<head>',()=>'<head>\n'+front);
write('studio.html',page);
// The small deck uses the same outlines as the studio with unused glyphs stripped.
const samples=[...template.matchAll(/<template[^>]*>([\s\S]*?)<\/template>/g)].map(m=>m[1]);
const fonts=Object.entries(Cue.weights).map(([w,style])=>{
 const k=`fonts/ShelfskipCue-${style}.ttf`;
 const tmp=path.join(dest,`${w}.woff2`);
 let bytes=built(k);
 if(small){
  let select=samples;
  if(w==='800')select=[...template.matchAll(/<(?:strong|b)\b[^>]*>([^<]+)</g)].map(m=>m[1]);
  if(w==='500')select=samples.filter(s=>s.includes('class="tiny"')||s.includes('class="spot desk mark"'));
  const chars=select.join(' ').replace(/<[^>]+>|@\{[^}]+\}/g,' ');
  const subset=[...new Set(chars)].filter(ch=>Object.hasOwn(project.glyphs,ch)).join('');
  if(!subset)return '';
  execFileSync('pyftsubset',[path.join(dir,k),'--text='+subset,'--flavor=woff2','--output-file='+tmp]);
  bytes=fs.readFileSync(tmp);fs.unlinkSync(tmp);
  if(bytes.toString('ascii',0,4)!=='wOF2')throw Error('Invalid preview font: '+style);
 }
 return `@font-face{font-family:Cue;font-weight:${w};src:url(data:font/${small?'woff2':'ttf'};base64,${bytes.toString('base64')})}`;
}).join('\n');
const defs=new Map();
const deck=template.replace(/@\{([a-z0-9-]+)\}/g,(_,id)=>{
 const svg=built('svg/'+id+'.svg').toString();
 defs.set(id,`<path id="cue-${id}" d="${svg.match(/ d="([^"]+)"/)[1]}"/>`);
 return `<svg viewBox="0 0 24 24" data-icon-id="${id}" role="img" aria-label="${svg.match(/aria-label="([^"]+)"/)[1]}"><use href="#cue-${id}"/></svg>`;
}).replace('/*FONTS*/',fonts).replace('<!--KIT-->','').replace('url(ORION)',`url(${image('backdrop')})`).replace('url(PLANETS)',`url(${image('planets')})`).replace('url(CENTRE)',`url(${image('centre')})`);
const paths=[...defs.values()].join('');
const compressed=gzipSync(paths,{level:9}).toString('base64');
const visual=small?deck.replace('<!--ICONS-->','').replace('draw();\n}',`draw();
const packed=Uint8Array.from(atob('${compressed}'),c=>c.charCodeAt(0));
new Response(new Blob([packed]).stream().pipeThrough(new DecompressionStream('gzip'))).text().then(paths=>{document.querySelector('defs').innerHTML=paths});
}`):deck.replace('<!--ICONS-->',paths);
write('review.html',visual);
console.log(JSON.stringify({files:Object.keys(files).length,zip:zip.length,studio:Buffer.byteLength(page),review:Buffer.byteLength(visual)}));
