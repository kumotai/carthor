import assert from "node:assert/strict";
import { SMS4Driver } from "../../nabu-sms4/src/lib/drivers/sms4/sms4-driver.ts";
import { SAVE_CHIPS } from "../../nabu-sms4/src/lib/drivers/sms4/sms4-chip-database.ts";

// Exercise the production read path after chip identification. The virtual
// adapter rejects gaps, extra packets and reads beyond physical capacity.
for (const chip of SAVE_CHIPS) {
  const storage = new Uint8Array(chip.sizeBytes);
  for (let i = 0; i < storage.length; i++) storage[i] = i ^ (i >>> 8) ^ (i >>> 16);
  let position = 0;
  let requested = 0;
  let terminated = false;
  const flag = chip.cmdTable[0] === 0x0f ? 0x0f : 0x07;
  const driver = new SMS4Driver({
    async send(packet) {
      if (packet.length === 0) {
        assert.ok(requested > 0 && !terminated);
        terminated = true;
        return;
      }
      assert.equal(requested, 0);
      assert.equal(packet.length, 32);
      assert.deepEqual([...packet.slice(0, 2)], [0x60, 0xa2]);
      const fields = new DataView(packet.buffer, packet.byteOffset, packet.byteLength);
      assert.equal(fields.getUint32(2, true), position);
      requested = fields.getUint32(6, true);
      assert.ok(requested > 0 && position + requested <= storage.length);
      assert.equal(packet[10], flag);
      assert.deepEqual([...packet.slice(11, 24)], chip.cmdTable.slice(1));
    },
    async receive(length) {
      assert.ok(terminated);
      assert.equal(length, requested);
      const reply = storage.slice(position, position + length);
      position += length;
      requested = 0;
      terminated = false;
      return reply;
    }
  });
  driver.cachedSaveChip = { ...chip, flag };
  assert.deepEqual(await driver.readSave({}), storage, chip.name);
  assert.equal(position, chip.sizeBytes);
}
console.log("Verified complete simulated save reads for " + SAVE_CHIPS.length + " chip definitions.");

// A serial EEPROM wraps its address back to zero when a read crosses its end.
// Use nonrepeating contents so shorter windows do not accidentally alias.
const eeprom = SAVE_CHIPS.find(chip => chip.name === "M95128");
function memoryDriver(memory) {
  let address = 0;
  const driver = new SMS4Driver({
    async send(packet) {
      if (packet.length) {
        assert.equal(packet[1], 0xa2);
        address = new DataView(packet.buffer,packet.byteOffset).getUint32(2,true);
      }
    },
    async receive(length) {
      return Uint8Array.from({length}, (_, i) => memory[(address+i) % memory.length]);
    }
  });
  return driver;
}
async function probeCapacity(memory) {
  return memoryDriver(memory).wrapProbeEepromSize(eeprom.cmdTable, 7);
}
for (let size = 512; size <= 131072; size *= 2) {
  const memory = new Uint8Array(size);
  let state = 17;
  for (let i = 0; i < size; i++) {
    state = (Math.imul(state,1664525) + 1013904223) >>> 0;
    memory[i] = state >>> 24;
  }
  assert.equal(await probeCapacity(memory), size, "EEPROM capacity " + size);
  if (size === 8192) {
    memory.set(memory.slice(0, 16), 512);
    assert.equal(await probeCapacity(memory), size, "Repeated header in a larger save");
    memory.fill(255, 0, 128);
    assert.equal(await probeCapacity(memory), size, "Blank header with saved progress later");
  }
}
assert.equal(await probeCapacity(new Uint8Array(8192).fill(255)), null);
for (const size of [8192, 65536, 131072]) {
  const sparse = new Uint8Array(size).fill(255);
  sparse[size - 1] = 37;
  assert.equal(await probeCapacity(sparse), size, "Save with a single changed byte at the end");
}
console.log("EEPROM wrap detection passed at nine capacities; a blank EEPROM remained unidentified.");
const mirrored = Uint8Array.from({length:8192}, (_, i) => (i % 4096) >>> 4);
for (const memory of [mirrored, new Uint8Array(8192).fill(255)]) {
  const driver = memoryDriver(memory);
  driver.cachedHeader = {validHeader:true, gameCode:"AYWE"};
  await driver.handleJedecProbe(Uint8Array.of(255,255,255,0,0,255,255,255,2));
  assert.equal(driver.cachedSaveChip.source, "catalog");
  assert.deepEqual(await driver.readSave({}), memory);
}
console.log("The catalog preserved all 8192 bytes for simulated mirrored-slot and erased Yoshi cartridges.");
