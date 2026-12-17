package com.extra.han.astradrives;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs on the PC without a real share. Check how the production FUSE adapter
 * answers the kernel before a read-only request can reach a server.
 */
public final class DiskCheck {
    private static int checks;
    private static void require(boolean good,String why) {
        if(!good)throw new AssertionError(why);
        checks++;
    }
    private interface Test { void run() throws Exception; }
    private static void rejected(Test task)throws Exception {
        try { task.run(); } catch(IllegalArgumentException denied) { checks++;return; }
        throw new AssertionError("Expected invalid argument");
    }
    private static ByteBuffer bytes(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static byte[] init() {
        return bytes(16).putInt(7).putInt(29).putInt(262144).putInt(0xffff).array();
    }
    private static void frame(ByteArrayOutputStream sink,long unique,int op,long node,byte[] body) throws IOException {
        frame(sink,unique,op,node,body,12345);
    }
    private static void frame(ByteArrayOutputStream sink,long unique,int op,long node,byte[] body,int caller) throws IOException {
        sink.write(bytes(40).putInt(40+body.length).putInt(op).putLong(unique).putLong(node)
            .putInt(caller).putInt(caller).putInt(2024).putInt(0).array());
        sink.write(body);
    }
    private static byte[] name(String value) {
        return (value+"\0").getBytes(StandardCharsets.UTF_8);
    }
    private static byte[] reply(ByteBuffer source,long id,int error){
        int n=source.getInt();
        require(n>=16 && n-4<=source.remaining(),"bad response length "+id);
        require(source.getInt()==error,"wrong error for "+id);
        require(source.getLong()==id,"wrong response id");
        byte[] b=new byte[n-16];source.get(b);
        if(error!=0)require(b.length==0,"error with body");
        return b;
    }
    private static void frames(boolean legacy) throws Exception {
        ByteArrayOutputStream wire=new ByteArrayOutputStream();
        wire.write(bytes(4).putInt(1).array());
        frame(wire,1,26,0,init());
        wire.write(new byte[4]); // the relay confirms the first kernel response
        frame(wire,2,3,1,new byte[0]);
        int[] mutations={4,8,9,10,11,12,35,45};
        int n=3;
        for(int op:mutations)frame(wire,n++,op,1,new byte[40]);
        frame(wire,11,1,1,name(".."));
        frame(wire,12,1,1,name("a\\b"));
        frame(wire,13,1,1,new byte[]{(byte)0xC3,0});
        frame(wire,14,1,1,new byte[]{'a'});
        frame(wire,15,3,442,new byte[0]);
        frame(wire,16,2,1,bytes(8).putLong(1).array());
        frame(wire,17,42,0,bytes(24).putInt(1).putInt(0).putLong(1).putLong(1).array());
        frame(wire,18,5,1,name("link"));
        frame(wire,19,14,1,bytes(4).putInt(1).array());
        frame(wire,20,38,0,new byte[0]);
        ByteArrayOutputStream sink=new ByteArrayOutputStream();
        AtomicBoolean ready=new AtomicBoolean();
        try(NetworkDisk disk=new NetworkDisk(new SmbShare("example.invalid","Demo",null,null,null,legacy,false),12345,12346)){
            disk.run(new ByteArrayInputStream(wire.toByteArray()),sink,()->ready.set(true));
        }
        ByteBuffer output=ByteBuffer.wrap(sink.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        require(ready.get() && output.get()=='R',"read-only handshake");
        ByteBuffer negotiated=ByteBuffer.wrap(reply(output,1,0)).order(ByteOrder.LITTLE_ENDIAN);
        require(negotiated.getInt()==7 && negotiated.getInt()==27,"FUSE version");
        ByteBuffer attr=ByteBuffer.wrap(reply(output,2,0)).order(ByteOrder.LITTLE_ENDIAN);
        require(attr.getInt(76)==0040555,"root mode");
        require(attr.getInt(84)==12345 && attr.getInt(88)==12346,"device-specific owner and group");
        for(int i=3;i<=10;i++)reply(output,i,-30);
        for(int i=11;i<=14;i++)reply(output,i,-22);
        reply(output,15,-116);
        reply(output,18,-38);
        reply(output,19,-30);
        reply(output,20,0);
        require(!output.hasRemaining(),"extra response after unmount");
    }
    private static void readOnlyClientOnWritableShare() throws Exception {
        ByteArrayOutputStream wire=new ByteArrayOutputStream();
        wire.write(bytes(4).putInt(1).array());
        frame(wire,1,26,0,init());
        wire.write(new byte[4]);
        int[] mutations={4,8,9,10,11,12,14,16,35,45};
        int n=2;
        for(int caller:new int[]{12346,12347,0}){
            for(int op:mutations)frame(wire,n++,op,1,bytes(40).putInt(2).array(),caller);
        }
        frame(wire,n,38,0,new byte[0]);
        ByteArrayOutputStream sink=new ByteArrayOutputStream();
        try(NetworkDisk disk=new NetworkDisk(new SmbShare("example.invalid","Demo",null,null,null,false,true),12345,12346)){
            disk.run(new ByteArrayInputStream(wire.toByteArray()),sink,()->{});
        }
        ByteBuffer output=ByteBuffer.wrap(sink.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        require(output.get()=='W',"writable share handshake");
        reply(output,1,0);
        for(int i=2;i<n;i++)reply(output,i,-30);
        reply(output,n,0);
        require(!output.hasRemaining(),"unexpected response after read-only client check");
    }
    private static void paths()throws Exception {
        for(String path:new String[]{"server/Books","\\\\SERVER\\Books\\","smb://server/Books/","SMB://Server/Books"})
            require(SharePath.parse(path).toString().equals("server/Books"),"path normalization");
        require(SharePath.parse("192.0.2.1/Audio/My Album").folder.equals("Audio/My Album"),"subfolder");
        require(SharePath.validName("Café #2 + 100%"),"unicode or punctuation");
        for(String s:new String[]{"","server","/share","server//x","server/../x","a/IPC$","a/./b","a/x?/b",
                "server:445/share","user@server/folder","smb://user:secret@server/share","smb://host/share?server=other",
                "127.0.0.1/Docs","224.0.0.1/Docs","192.0.2.999/Folder","025.1.2.3/Books","pc/f/\u202eb","s/a\\..\\b"})
            rejected(()->SharePath.parse(s));
        rejected(()->new SmbShare("example.invalid","lab",null,"user","",true,false));
        rejected(()->new SmbShare("example.invalid","lab",null,null,null,true,true));
    }
    private static void profiles() throws Exception {
        for(String model:new String[]{"H632B","H620B"}) {
            SenseProfile p=SenseProfile.forDevice(model,31);
            require(p.fileManager.equals("com.jawon.han.filemanager"),"BS6 File Manager");
            require(p.entryPoint.equals("com.jawon.han.filemanager.DiskListActivity"),"BS6 entry point");
            require(p.player.equals("com.jawon.han.media.player"),"BS6 player");
            rejected(()->SenseProfile.forDevice(model,35));
        }
        for(String model:new String[]{"H732B","H740B"}) {
            SenseProfile p=SenseProfile.forDevice(model,35);
            require(p.fileManager.equals("com.selvashc.filemanager"),"BS7 File Manager");
            require(p.entryPoint.equals("com.selvashc.filemanager.RootActivity"),"BS7 entry point");
            require(p.player.equals("com.selvashc.media.player"),"BS7 player");
            rejected(()->SenseProfile.forDevice(model,31));
        }
        rejected(()->SenseProfile.forDevice("Unknown",35));
    }
    public static void main(String[] args)throws Exception{
        profiles();
        paths();
        frames(false);
        frames(true);
        readOnlyClientOnWritableShare();
        System.out.println("Passed "+checks+" checks on models, share paths, read-only access and FUSE replies.");
    }
}
