import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
const source=fs.readFileSync('public/shttps-player/player.js','utf8');
const block=source.slice(source.indexOf('  const RESUME_STORE'),source.indexOf('  function getEffectiveCurrentTime()'));
const storage=new Map();
const context=vm.createContext({
  localStorage:{getItem:k=>storage.get(k)||null,setItem:(k,v)=>storage.set(k,v)},
  videoEl:{readyState:4,error:null,seeking:false},
  getEffectiveCurrentTime:()=>120,
  getTotalDuration:()=>600
});
vm.runInContext(block+'\nthis.api={restoreResume,saveResume,finishResume,readResumeStore,writeResumeStore};',context);
const {api}=context;
const id='a'.repeat(64), other='b'.repeat(64);
assert.equal(api.restoreResume({mediaIdentity:id,duration:600}),0);
api.saveResume(true);
assert.equal(api.restoreResume({mediaIdentity:id,duration:600}),120);
assert.equal(api.restoreResume({mediaIdentity:other,duration:600}),0);
assert.equal(api.restoreResume({mediaIdentity:id,duration:125}),0);
api.restoreResume({mediaIdentity:id,duration:600}); api.finishResume();
assert.equal(api.restoreResume({mediaIdentity:id,duration:600}),0);
const many={};for(let i=0;i<120;i++)many[i.toString(16).padStart(64,'0')]={seconds:12,at:Date.now()};
api.writeResumeStore(many);
assert.equal(Object.keys(api.readResumeStore()).length,100);
console.log('PASS: resume save, restore, changed-file isolation, completed cleanup, bounds');
