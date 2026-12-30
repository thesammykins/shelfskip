#!/usr/bin/env node
// JSON in, JSON report out. A build never writes into its sources or an existing export.
'use strict';
const fs=require('node:fs'),path=require('node:path'),Cue=require('./cue.js');
const read=p=>JSON.parse(fs.readFileSync(p,'utf8'));
const dict=v=>v && typeof v==='object' && !Array.isArray(v);
function apply(project,edits){
  if(!dict(edits)||!Object.keys(edits).length)throw Error('Expected an add or replace object.');
  for(const [action,tables] of Object.entries(edits)){
    if(!['add','replace'].includes(action)||!dict(tables)||!Object.keys(tables).length)throw Error('Expected add or replace.');
    for(const [table,rows] of Object.entries(tables)){
      if(!['glyphs','icons'].includes(table)||!dict(rows)||!Object.keys(rows).length)throw Error('Expected glyphs or icons.');
      for(const [id,item] of Object.entries(rows)){
        const exists=Object.hasOwn(project[table],id);
        if(exists!==(action==='replace'))throw Error(`${table}/${id}: ${exists?'already exists, use replace':'missing, use add'}.`);
        Cue.validateEntry(id,item,table==='icons');
        project[table][id]=item;
      }
    }
  }
}
function load(input,edits){
  const project=input?read(input):{version:1,glyphs:structuredClone(require('./letters.js')),icons:structuredClone(require('./symbols.js'))};
  Cue.validate(project);
  for(const edit of edits)apply(project,read(edit));
  Cue.validate(project);return project;
}
const defaultEdit=path.join(__dirname,'delay.json');
function build(project,dir){
  const files=Cue.exportsFor(project);
  files['project.json']=JSON.stringify(project,null,2)+'\n';
  files['specimen.html']=require('./specimen.js')(project,files);
  fs.mkdirSync(dir,{recursive:true});
  if(fs.readdirSync(dir).length)throw Error('Choose a fresh output folder.');
  for(const [key,bytes] of Object.entries(files)){
    const dest=path.join(dir,key);fs.mkdirSync(path.dirname(dest),{recursive:true});fs.writeFileSync(dest,bytes,{flag:'wx'});
  }
  return files;
}
function run(args){
  const [action,...rest]=args;
  if(!['build','inspect','coverage'].includes(action))throw Error('studio.js build DIR | inspect glyphs|icons ID | coverage TEXT   [--base | --source project.json] [edits.json ...]');
  const target=rest.shift(),id=action==='inspect'?rest.shift():null;
  if(!target)throw Error('Supply an output directory, table or sample text.');
  const baseline=rest[0]==='--base', custom=rest[0]==='--source';
  if(baseline||custom)rest.shift();
  const input=custom?rest.shift():null;
  if(custom&&!input)throw Error('Missing project.json.');
  const project=load(input,baseline||custom?rest:[defaultEdit,...rest]);
  if(action==='inspect'){
    if(!['glyphs','icons'].includes(target)||!Object.hasOwn(project[target],id))throw Error('Unknown entry.');
    return project[target][id];
  }
  if(action==='coverage'){
    const chars=[...new Set(target.normalize('NFC'))];
    return {codePoints:chars.length,fallback:chars.filter(ch=>!Object.hasOwn(project.glyphs,ch))};
  }
  const files=build(project,target);
  return {directory:target,characters:Object.keys(project.glyphs).length,icons:Object.keys(project.icons).length,
    fonts:Object.keys(files).filter(k=>k.endsWith('.ttf')),digitAdvance:project.glyphs['0'].advance,proof:'specimen.html'};
}
module.exports={apply,load,build,defaultEdit};
if(require.main===module)try{console.log(JSON.stringify(run(process.argv.slice(2))))}catch(e){console.error(JSON.stringify({error:e.message}));process.exitCode=1}
