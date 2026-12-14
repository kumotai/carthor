package com.kouzex.thortest;

import com.kouzex.ds.*;
import java.nio.file.*;
class KeyScheduleCheck {
 public static void main(String[] args)throws Exception {
  CartridgeKey1 key=new CartridgeKey1(Files.readAllBytes(Paths.get(args[0])),0x4a475049);
  if(key.encrypt(0x4000000000000000L)!=0xbd90dfe6eb30e8ceL || key.encrypt(0x1000000000000001L)!=0x90042699555181bfL)throw new AssertionError();
  System.out.println("Derived activation and chip-ID commands match hardware-tested Japanese SoulSilver vectors");
 }
}
