import {SMS4Driver} from "../../nabu-sms4/src/lib/drivers/sms4/sms4-driver";
import {transportForDevice} from "../../../outputs/thor-sms4/native";
import {verifiedBackup} from "../../../outputs/thor-sms4/verify.mjs";
import {sendSaveRange} from "../../../outputs/thor-sms4/save-write.mjs";
import {restoreConfirmedSave,supportsM45Restore,writeCartridgeSave,writeM45Sectors} from "../../../outputs/thor-sms4/manual-restore.mjs";

const originalHash="752ad8ae272ffa36152de9273a2de06a72bea24d812aae97814da9911adfaa73";
const targetHash="7eb6de186fcfd2db0ff9d5681bb1b1f08bccec70510dd0938abf3cfdc06c23bf";
const edits=[[0x64,143,96],[0x66,144,110],[0xf626,203,36],[0xf627,129,236],
             [0x40064,143,96],[0x40066,144,110],[0x4f626,31,240],[0x4f627,161,204]];
const wait=ms=>new Promise(resolve=>setTimeout(resolve,ms));
const hash=async data=>Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256",data)),b=>b.toString(16).padStart(2,"0")).join("");
(async()=>{
 const usb=transportForDevice();
 let d=new SMS4Driver(usb);
 const connect=async()=>{await usb.connect(); d=new SMS4Driver(usb);await d.initialize();};
 const read=async()=>{
   for(let attempt=0;;attempt++){
     try{
       const v=await verifiedBackup(d);
       if(v.cart.meta.gameCode!=="IPGJ")throw Error("Wrong cart");
       d.verifiedM45Parameters();
       return v.data;
     }catch(e){
       window.ThorUSB.reportChip("Read attempt "+attempt+": "+e.message);
       if(attempt>=2 || String(e).includes("Wrong cart"))throw e;
       await usb.disconnect();await wait(500);await connect();
     }
   }
 };
 try{
   await connect();
   if(window.Probe.mode()==="yoshi-roundtrip"){
     d.on("onLog",msg=>window.ThorUSB.reportChip("Yoshi: "+msg));
     const original=await verifiedBackup(d);
     const baseline=await hash(original.data);
     if(original.cart.meta.gameCode!=="AYWE" || original.data.length!==8192 ||
        baseline!=="8fe3dbee3c0b586b1fbe2d6cb0ef8d26c17e8104cda7a03b32debcc3cdd21c83")
       throw Error("Inserted cartridge differs from archived Yoshi backup");
     const target=original.data.slice();
     target[target.length-1]^=1;
     let previous=original.data;
     for(const data of [target,original.data]){
       const result=await restoreConfirmedSave(d,{cart:original.cart,previousSave:previous,data},
         async(code,bytes)=>{
           if(code!=="AYWE" || await hash(bytes)!==await hash(previous))throw Error("Unexpected pre-write backup");
         },
         (current,target)=>writeCartridgeSave(d,current,target,msg=>window.ThorUSB.reportChip(msg)));
       if(!result.changed)throw Error("Expected a changed save");
       window.ThorUSB.reportChip("Yoshi: page sent, reopening for verification");
       await usb.disconnect();await wait(1000);await connect();
       d.on("onLog",msg=>window.ThorUSB.reportChip("Yoshi: "+msg));
       const checked=await verifiedBackup(d);
       if(checked.cart.meta.gameCode!=="AYWE" || await hash(checked.data)!==await hash(data))
         throw Error("Full EEPROM verification failed: "+await hash(checked.data));
       previous=checked.data;
     }
     window.Probe.finishTest("PASS: Yoshi changed "+await hash(target)+"; original restored "+baseline);return;
   }
   if(window.Probe.mode()==="inspect-save"){
     d.on("onLog",msg=>window.ThorUSB.reportChip(msg));
     const cart=await d.detectCartridge("nds_save");
     if(!cart?.meta.gameCode || cart.meta.is3DS)throw Error("Could not identify a DS cartridge");
     const label=cart.meta.gameCode+" chip="+cart.meta.saveChipName+" source="+cart.meta.saveChipSource;
     if(!cart.saveSize){window.Probe.finishTest("INCONCLUSIVE: "+label+" save size unknown");return;}
     const checked=await verifiedBackup(d);
     if(checked.cart.meta.gameCode!==cart.meta.gameCode || checked.data.length!==cart.saveSize)
       throw Error("Cartridge changed during inspection");
     window.Probe.finishTest("PASS: "+label+" bytes="+checked.data.length+" SHA-256="+await hash(checked.data));return;
   }
   if(["black2-roundtrip","brain-roundtrip"].includes(window.Probe.mode())){
     const brain=window.Probe.mode()==="brain-roundtrip";
     const code=brain?"ANDP":"IREO";
     const baseline=brain?"205516f73182bf3d7a468a257d26f7773aa6176414f2fa5bcf6a1ab80a17448b":
       "42d0164f97a54c61d02ce5eff5e352b98de8f8e7757a5c7b7a53c6146f27ff25";
     const original=await verifiedBackup(d);
     const originalHash=await hash(original.data);
     if(original.cart.meta.gameCode!==code || !supportsM45Restore(original.cart) || originalHash!==baseline)
       throw Error("Inserted cartridge differs from the archived "+code+" backup");
     const target=original.data.slice();
     target[target.length-1]^=1;
     const targetHash=await hash(target);
     const progress=msg=>window.ThorUSB.reportChip(msg);
     await writeM45Sectors(d,original,target,progress);
     const changed=await verifiedBackup(d);
     if(changed.cart.meta.gameCode!==code || await hash(changed.data)!==targetHash)throw Error("Changed save did not verify");
     await writeM45Sectors(d,changed,original.data,progress);
     await usb.disconnect();await connect();
     const restored=await verifiedBackup(d);
     if(restored.cart.meta.gameCode!==code || await hash(restored.data)!==originalHash)throw Error("Original did not verify");
     window.Probe.finishTest("PASS: "+code+" changed "+targetHash+"; original restored "+originalHash);return;
   }
   const before=await read(), initialHash=await hash(before);
   window.ThorUSB.reportChip("Physical save SHA-256 "+initialHash);
   if(window.Probe.mode()!=="rename-kuso"){window.Probe.finishTest("PASS: read-only "+initialHash);return;}
   const target=Uint8Array.from(atob(window.Probe.editedSave()),ch=>ch.charCodeAt(0));
   const original=target.slice();
   for(const [i,old] of edits)original[i]=old;
   if(await hash(original)!==originalHash || await hash(target)!==targetHash)throw Error("Backup identity mismatch");
   const partial=original.slice();partial.fill(255,256,65536);partial.set(target.slice(0,256));
   const first=original.slice();first.set(target.slice(0,65536));
   if(![originalHash,targetHash,await hash(partial),await hash(first)].includes(initialHash))throw Error("Unexpected cartridge state "+initialHash);
   for(const offset of [0,0x40000]){
     const sector=target.slice(offset,offset+65536);
     if(sector.every((v,i)=>before[offset+i]===v))continue;
     window.ThorUSB.reportChip("Submitting full sector at "+offset.toString(16));
     await sendSaveRange(b=>usb.send(b),offset,sector,d.verifiedM45Parameters());
     await wait(2000);
     before.set(sector,offset);
     const actual=await read();
     if(await hash(actual)!==await hash(before))throw Error("Sector read-back mismatch at "+offset.toString(16)+": "+await hash(actual));
   }
   window.Probe.finishTest("PASS: full physical cartridge verified against edited save "+targetHash);
 }catch(e){window.Probe.finishTest("FAIL: "+e.message);}
 finally{await usb.disconnect();}
})();
