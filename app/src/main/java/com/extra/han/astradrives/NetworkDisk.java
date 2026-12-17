package com.extra.han.astradrives;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.codelibs.jcifs.smb.impl.SingleEntry;
import org.codelibs.jcifs.smb.impl.SmbRandomAccessFile;

/**
 * Linux FUSE 7.23 through 7.27 for a single share. The privileged relay is synchronous.
 * Frames come exclusively from /dev/fuse. Only the SMB adapter sees network data.
 */
public final class NetworkDisk implements AutoCloseable {
    private static final int MAX = 256*1024;
    private final int fileManagerUid, playerUid;
    private static final int LOOKUP=1, FORGET=2, GETATTR=3, SETATTR=4, MKNOD=8, MKDIR=9,
        UNLINK=10, RMDIR=11, RENAME=12, OPEN=14, READ=15, WRITE=16, STATFS=17,
        RELEASE=18, FSYNC=20, GETXATTR=22, LISTXATTR=23, FLUSH=25, INIT=26,
        OPENDIR=27, READDIR=28, RELEASEDIR=29, FSYNCDIR=30, ACCESS=34, CREATE=35,
        INTERRUPT=36, DESTROY=38, BATCH_FORGET=42, RENAME2=45;
    private static final class Err extends IOException {
        final int number;
        Err(int number) {this.number=number;}
    }
    private static final class Node {
        final long id;
        String path;
        long references;
        int open;
        Node(long id,String path){this.id=id;this.path=path;}
    }
    private static final class Handle {
        final Node node;
        SmbRandomAccessFile file;
        boolean writing,dirty;
        List<Entry> entries;
        Handle(Node n){node=n;}
        void sync() throws IOException {
            if(dirty){SingleEntry.sync(file);dirty=false;}
        }
        void close()throws IOException {
            if(file!=null)try{sync();}finally{file.close();}
        }
    }
    private static final class Entry {
        final byte[] name;
        final boolean dir;
        Entry(String name,boolean dir){this.name=name.getBytes(StandardCharsets.UTF_8);this.dir=dir;}
    }
    private long next=2;
    private final Map<String,Node> paths=new HashMap<>();
    private final Map<Long,Node> nodes=new HashMap<>();
    private final Map<Long,Handle> handles=new HashMap<>();
    private final SmbShare smb;
    private final ByteBuffer in=ByteBuffer.allocate(MAX).order(ByteOrder.LITTLE_ENDIAN);
    private final ByteBuffer out=ByteBuffer.allocate(MAX).order(ByteOrder.LITTLE_ENDIAN);
    private boolean initialized;
    private int networkFailures;
    public NetworkDisk(SmbShare smb,int fileManagerUid,int playerUid){
        if(fileManagerUid<10000 || fileManagerUid>=20000 || playerUid<10000 || playerUid>=20000 ||
                fileManagerUid==playerUid)
            throw new IllegalArgumentException("Unexpected Selvas app identities");
        this.fileManagerUid=fileManagerUid;
        this.playerUid=playerUid;
        this.smb=smb;
        Node root=new Node(1,"");
        paths.put("",root);nodes.put(1L,root);
    }
    private Node node(long id)throws Err {
        Node n=nodes.get(id);
        if(n==null||n.path==null)throw new Err(116);
        return n;
    }
    private void drop(Node n) {
        if(n.id!=1 && n.references<=0 && n.open==0){
            nodes.remove(n.id);
            if(n.path!=null)paths.remove(n.path,n);
        }
    }
    private void forget(long id,long count) {
        Node n=nodes.get(id);
        if(n!=null && count>0){n.references=Math.max(n.references-count,0);drop(n);}
    }
    private String child(long parent) throws IOException {
        int start=in.position(),end=start;
        while(end<in.limit() && in.get(end)!=0)end++;
        if(end==in.limit() || end==start || end-start>255)throw new Err(22);
        String name=new String(in.array(),start,end-start,StandardCharsets.UTF_8);
        in.position(end+1);
        if(!SharePath.validName(name))throw new Err(22);
        String dir=node(parent).path;
        if(dir.length()+name.length()>4094)throw new Err(36);
        return dir.isEmpty()?name:dir+"/"+name;
    }
    private void attr(Node node,SmbShare.Info f) {
        long size=f.dir?4096:Math.max(0,f.size), millis=Math.max(0,f.time);
        // Public paths exist only in the approved private mount namespaces. Other
        // readers are allowed to open files there, never to write as File Manager.
        int mode=f.dir?0040555:0100444;
        if(!f.readOnly)mode|=0200;
        out.putLong(node.id).putLong(size).putLong((size+511)/512);
        for(int i=0;i<3;i++)out.putLong(millis/1000);
        for(int i=0;i<3;i++)out.putInt((int)(millis%1000)*1000000);
        out.putInt(mode).putInt(f.dir?2:1).putInt(fileManagerUid).putInt(playerUid).putInt(0).putInt(4096).putInt(0);
    }
    private Node lookup(String path)throws IOException{
        SmbShare.Info info=smb.stat(path);
        Node n=paths.get(path);
        if(n==null){
            n=new Node(next++,path);
            paths.put(path,n);nodes.put(n.id,n);
        }
        n.references++;
        out.putLong(n.id).putLong(1).putLong(1).putLong(1).putInt(0).putInt(0);
        attr(n,info);
        return n;
    }
    private Handle handle(long fh,boolean dir)throws Err{
        Handle h=handles.get(fh);
        if(h==null || dir!=(h.file==null))throw new Err(9);
        return h;
    }
    private void open(Node node,boolean dir,int flags) throws IOException {
        if(handles.size()>=256)throw new Err(24);
        Handle h=new Handle(node);
        if(!dir){
            h.writing=(flags&3)!=0;
            if(h.writing&&!smb.writable)throw new Err(30);
            h.file=smb.open(node.path,h.writing);
        }
        long id=next++;
        handles.put(id,h);
        node.open++;
        out.putLong(id).putInt(0).putInt(0);
    }
    private void release(long id) throws IOException {
        Handle h=handles.remove(id);
        if(h!=null){h.node.open--;drop(h.node);h.close();}
    }
    private void readDir(Handle h,long offset,int size) throws IOException {
        if(h.entries==null){
            List<Entry> entries=new ArrayList<>();
            entries.add(new Entry(".",true));entries.add(new Entry("..",true));
            for(Map.Entry<String,SmbShare.Info> item:smb.list(node(h.node.id).path).entrySet())
                entries.add(new Entry(item.getKey(),item.getValue().dir));
            h.entries=entries;
        }
        if(offset<0||offset>h.entries.size())throw new Err(22);
        for(int i=(int)offset;i<h.entries.size();i++){
            Entry e=h.entries.get(i);
            int len=(24+e.name.length+7)&~7;
            if(len>size || out.remaining()<len)break;
            out.putLong(-1L).putLong(i+1L).putInt(e.name.length).putInt(e.dir?4:8).put(e.name);
            while((out.position()&7)!=0)out.put((byte)0);
            size-=len;
        }
    }
    private void setattr(Node n) throws IOException {
        if(!smb.writable)throw new Err(30);
        int valid=in.getInt(40);
        if((valid&6)!=0)throw new Err(1);
        if((valid&8)!=0){
            long size=in.getLong(56);
            if(size<0)throw new Err(22);
            if((valid&64)!=0) {
                Handle h=handle(in.getLong(48),false);
                if(!h.writing)throw new Err(9);
                h.file.setLength(size);h.dirty=true;
            }else try(SmbRandomAccessFile f=smb.open(n.path,true)){f.setLength(size);}
            smb.change(n.path);
        }
        if((valid&288)!=0) {
            long time=(valid&256)!=0?System.currentTimeMillis():in.getLong(80)*1000+in.getInt(100)/1000000;
            smb.touch(n.path,time);
        }
        if((valid&1)!=0 && (valid&~(1|64|1024|2048))==0)throw new Err(95);
    }
    private void rename(long parent,boolean v2)throws IOException {
        long to=in.getLong();
        int flags=0;
        if(v2){flags=in.getInt();in.getInt();}
        if((flags&~1)!=0)throw new Err(22);
        String src=child(parent),dst=child(to);
        if(src.equals(dst))return;
        if(dst.startsWith(src+"/"))throw new Err(22);
        smb.move(src,dst,(flags&1)==0);
        Node previous=paths.remove(dst);
        if(previous!=null)previous.path=null;
        for(Node n:nodes.values()){
            if(n.path!=null && (n.path.equals(src)||n.path.startsWith(src+"/"))){
                paths.remove(n.path);
                n.path=dst+n.path.substring(src.length());
                paths.put(n.path,n);
            }
        }
    }
    private void request(int op,long id) throws IOException {
        if(!initialized && op!=INIT)throw new Err(71);
        // Enforce read-only access even if another app receives a writable
        // descriptor. Offset 24 is the kernel-supplied uid in fuse_in_header.
        if(in.getInt(24)!=fileManagerUid) {
            switch(op) {
                case WRITE:case SETATTR:case CREATE:case MKDIR:case MKNOD:
                case UNLINK:case RMDIR:case RENAME:case RENAME2:
                    throw new Err(30);
                case OPEN:
                    if((in.getInt(40)&3)!=0)throw new Err(30);
                    break;
            }
        }
        switch(op) {
            case INIT:{
                int major=in.getInt(),minor=in.getInt(),ahead=in.getInt(),flags=in.getInt();
                if(major!=7 || minor<23 || initialized)throw new Err(71);
                out.putInt(7).putInt(Math.min(minor,27)).putInt(Math.min(ahead,131072)).putInt(flags&33);
                out.putShort((short)8).putShort((short)6).putInt(65536).putInt(1000000);
                while(out.position()<80)out.putInt(0);
                initialized=true;
                break;
            }
            case LOOKUP:lookup(child(id));break;
            case GETATTR:case SETATTR:{
                Node n=node(id);
                if(op==SETATTR)setattr(n);
                out.putLong(1).putInt(0).putInt(0);attr(n,smb.stat(n.path));break;
            }
            case OPEN:case OPENDIR:open(node(id),op==OPENDIR,in.getInt());break;
            case RELEASE:case RELEASEDIR:release(in.getLong());break;
            case FSYNC:case FLUSH:handle(in.getLong(),false).sync();break;
            case FSYNCDIR:case DESTROY:case ACCESS:case LISTXATTR:break;
            case GETXATTR:throw new Err(61);
            case READ:case READDIR:case WRITE:{
                long fh=in.getLong(),offset=in.getLong();
                int count=in.getInt();
                if(offset<0||count<0||count>131072)throw new Err(22);
                Handle h=handle(fh,op==READDIR);
                if(op==READDIR){readDir(h,offset,count);break;}
                h.file.seek(offset);
                if(op==WRITE){
                    if(!h.writing || !smb.writable)throw new Err(30);
                    if(count!=in.limit()-80)throw new Err(22);
                    h.file.write(in.array(),80,count);h.dirty=true;
                    if(h.node.path!=null)smb.change(h.node.path);
                    out.putInt(count).putInt(0);
                }else{
                    int total=0;
                    while(total<count){
                        int n=h.file.read(out.array(),16+total,count-total);
                        if(n<=0)break;
                        total+=n;
                    }
                    out.position(16+total);
                }
                break;
            }
            case CREATE:case MKDIR:case MKNOD:{
                if(!smb.writable)throw new Err(30);
                int flags=in.getInt(40);
                if(op==MKNOD && (flags&0170000)!=0100000)throw new Err(1);
                in.position(op==MKDIR?48:56);
                String path=child(id);
                smb.create(path,op==MKDIR);
                Node n=lookup(path);
                if(op==CREATE)try{open(n,false,flags);}catch(IOException e){forget(n.id,1);throw e;}
                break;
            }
            case UNLINK:case RMDIR:{
                if(!smb.writable)throw new Err(30);
                String path=child(id);
                smb.remove(path,op==RMDIR);
                Node n=paths.remove(path);
                if(n!=null)n.path=null;
                break;
            }
            case RENAME:case RENAME2:
                if(!smb.writable)throw new Err(30);
                rename(id,op==RENAME2);break;
            case STATFS:{
                long[] values=smb.space();
                out.putLong(values[0]/4096).putLong(values[1]/4096).putLong(values[1]/4096);
                out.putLong(0).putLong(0).putInt(4096).putInt(255).putInt(4096);
                while(out.position()<96)out.putInt(0);
                break;
            }
            case INTERRUPT:throw new Err(11);
            default:throw new Err(38);
        }
    }
    private int code(DataInputStream input)throws IOException{return Integer.reverseBytes(input.readInt());}
    public void run(InputStream stream,OutputStream output,Runnable ready)throws IOException{
        DataInputStream input=new DataInputStream(stream);
        output.write(smb.writable?'W':'R');output.flush();
        int result=code(input);
        if(result!=1)throw new MountException(result);
        while(true) {
            in.clear();out.clear();
            input.readFully(in.array(),0,40);
            int size=in.getInt(),op=in.getInt();
            long unique=in.getLong(),id=in.getLong();
            if(size<40 || size>MAX)throw new IOException("Bad frame");
            input.readFully(in.array(),40,size-40);
            in.limit(size);in.position(40);
            if(op==FORGET){forget(id,in.getLong());continue;}
            if(op==BATCH_FORGET){
                int count=in.getInt();in.getInt();
                if(count<0||count>in.remaining()/16)throw new IOException("Bad batch");
                for(int i=0;i<count;i++)forget(in.getLong(),in.getLong());
                continue;
            }
            out.position(16);
            int error=0;
            try{
                request(op,id);
                networkFailures=0;
            }catch(Err e){error=e.number;}
             catch(IOException|RuntimeException e){
                error=SmbShare.errno(e);
                if(error==110||error==113||error==107||error==5)networkFailures++;
            }
            if(error!=0)out.position(16);
            out.putInt(0,out.position());out.putInt(4,-error);out.putLong(8,unique);
            output.write(out.array(),0,out.position());output.flush();
            if(op==INIT){
                if(error!=0||code(input)!=0)throw new MountException(-1);
                ready.run();
            }
            if(op==DESTROY||networkFailures>=3)return;
        }
    }
    @Override public void close(){
        for(Handle h:handles.values())try{h.close();}catch(IOException ignored){}
        handles.clear();
        smb.close();
    }
    public static final class MountException extends IOException {
        public final int reason;
        MountException(int reason){this.reason=reason;}
    }
}
