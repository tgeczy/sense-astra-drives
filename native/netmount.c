// Fixed-purpose, on-demand FUSE relay. No passwords, network sockets, SMB parser,
// caller-supplied shell commands, mount paths, or public system-wide mount points.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <dirent.h>
#include <signal.h>
#include <poll.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/mount.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/time.h>
#include <unistd.h>
#include <linux/fuse.h>
#include <stddef.h>
#include "wifi.h"

#include "identities.h"
#define SOCKET_NAME APP ".net.v1"
#define PARENT "/storage/emulated/0"
#define LEAF "AstraNetwork"
#define TARGET PARENT "/" LEAF
#define SRC "AstraNetwork"
#define LIMIT (256*1024)
#define PRIVATE BASEDIR "/.network"
#define VIEWLOCK BASEDIR "/view.lock"
struct client {uid_t uid; const char *name;};
static struct client clients[]={
    { 0, FM }, {0, MP}, {0, NOTE}, {0, WORD}
};
static volatile sig_atomic_t quitting;
static void quit(int sig) { (void)sig; quitting=1; }
static int check_proc(int pid,uid_t uid,const char *name) {
    if (pid<=1 || !app_uid(uid)) return 0;
    struct stat st;
    char path[96], cmd[120]={0};
    snprintf(path,sizeof(path),"/proc/%d",pid);
    if(stat(path,&st) || st.st_uid!=uid)return 0;
    snprintf(path,sizeof(path),"/proc/%d/cmdline",pid);
    int fd=open(path,O_RDONLY|O_CLOEXEC);
    if(fd<0)return 0;
    ssize_t n=read(fd,cmd,sizeof(cmd)-1);
    close(fd);
    return n>0 && !strcmp(cmd,name);
}
static int appns(int pid,uid_t uid,const char *name,ino_t *ino) {
    char path[90]; struct stat ns,init;
    snprintf(path,sizeof(path),"/proc/%d/ns/mnt",pid);
    int fd=open(path,O_RDONLY|O_CLOEXEC);
    if(fd<0)return -1;
    if(fstat(fd,&ns)||stat("/proc/1/ns/mnt",&init)||ns.st_ino==init.st_ino|| !check_proc(pid,uid,name)){
        close(fd);return -1;
    }
    *ino=ns.st_ino;
    return fd;
}
static int transfer(int fd,void *data,size_t n,int sending){
    uint8_t *p=data;
    while(n && !quitting){
        ssize_t done=sending?send(fd,p,n,MSG_NOSIGNAL):recv(fd,p,n,0);
        if(done<0 && errno==EINTR)continue;
        if(done<=0)return -1;
        p+=done;n-=(size_t)done;
    }
    return n?-1:0;
}
static int connect_ui(void){
    struct sockaddr_un un={.sun_family=AF_UNIX};
    memcpy(un.sun_path+1,SOCKET_NAME,strlen(SOCKET_NAME));
    int sock=socket(AF_UNIX,SOCK_STREAM|SOCK_CLOEXEC,0);
    if(sock<0)return -1;
    struct timeval tv={.tv_sec=22};
    setsockopt(sock,SOL_SOCKET,SO_RCVTIMEO,&tv,sizeof(tv));
    setsockopt(sock,SOL_SOCKET,SO_SNDTIMEO,&tv,sizeof(tv));
    struct ucred cred;
    socklen_t len=sizeof(cred);
    if(connect(sock,(struct sockaddr *)&un, offsetof(struct sockaddr_un,sun_path)+1+strlen(SOCKET_NAME)) ||
        getsockopt(sock,SOL_SOCKET,SO_PEERCRED,&cred,&len) || cred.uid!=owners[APP_ID] ||
        !check_proc(cred.pid,owners[APP_ID],APP)) {
        perror("Astra guest socket");close(sock);return -1;
    }
    return sock;
}
// Verify the parent is a private/slave mount and not shared with other apps.
static int target_status(void) {
    FILE *f=fopen("/proc/self/mountinfo","re");
    if(!f)return -1;
    char buf[4096];int priv=0,result=0;
    while(fgets(buf,sizeof(buf),f)){
        char *type=strstr(buf," - ");
        if(!type)continue;
        if(strstr(buf," /storage/emulated ") && !strstr(buf," shared:") && strstr(type," - fuse "))priv=1;
        if(strstr(buf," " TARGET " "))result=strstr(type," - fuse " SRC " ")?1:-1;
    }
    fclose(f);return priv?result:-1;
}
static int private_status(void) {
    FILE *f=fopen("/proc/self/mountinfo","re");
    if(!f)return -1;
    char buf[4096];int result=0;
    while(fgets(buf,sizeof(buf),f))if(strstr(buf," " PRIVATE " "))
        result=strstr(buf," - fuse " SRC " ")?1:-1;
    fclose(f);return result;
}
static int mountdir(int *created) {
    if(target_status()!=0)return -1;
    int parent=open(PARENT,O_DIRECTORY|O_NOFOLLOW|O_CLOEXEC);
    if(parent<0)return -1;
    if(!mkdirat(parent,LEAF,0700))*created=1;
    else if(errno!=EEXIST){close(parent);return -1;}
    int fd=openat(parent,LEAF,O_NOFOLLOW|O_DIRECTORY|O_CLOEXEC);
    struct stat a,b;
    int ok=fd>=0 && !fstat(parent,&a)&&!fstat(fd,&b)&&a.st_dev==b.st_dev;
    close(parent);
    if(!ok){if(fd>=0)close(fd);return -1;}
    DIR *d=fdopendir(dup(fd));
    if(!d){close(fd);return -1;}
    struct dirent *e;
    errno=0;
    while((e=readdir(d)))if(strcmp(e->d_name,".") && strcmp(e->d_name,"..")){ok=0;break;}
    if(errno)ok=0;
    closedir(d);
    if(!ok){close(fd);return -1;}
    return fd;
}
static int viewlock(void){
    int fd=open(VIEWLOCK,O_CREAT|O_RDWR|O_CLOEXEC|O_NOFOLLOW,0600);
    if(fd<0 || flock(fd,LOCK_EX))return -1;
    return fd;
}
// The staging directory is accessible only to root. The actual path is bound
// inside each approved app's own mount namespace. Only File Manager can write.
static int view(int pid) {
    if(viewlock()<0 || private_status()!=1)return 1;
    int ns=-1,readonly=1,created=0;
    ino_t ino=0;
    for(size_t i=0;i<sizeof(clients)/sizeof(clients[0]);i++){
        ns=appns(pid,clients[i].uid,clients[i].name,&ino);
        if(ns>=0){readonly=i!=0;break;}
    }
    if(ns<0 || setns(ns,CLONE_NEWNS) || private_status()!=1)return 1;
    if(target_status()==1)return 0;
    int fd=mountdir(&created);
    if(fd<0){perror("Network target");return 1;}
    char dst[64];
    snprintf(dst,sizeof(dst),"/proc/self/fd/%d",fd);
    if(mount(PRIVATE,dst,NULL,MS_BIND,NULL)){perror("Network bind");return 1;}
    if(target_status()!=1)return 1;
    if(readonly && mount(NULL,TARGET,NULL,MS_BIND|MS_REMOUNT|MS_RDONLY|MS_NODEV|MS_NOEXEC|MS_NOSUID|MS_NOATIME,NULL)){
        perror("Network read-only");
        umount2(TARGET,MNT_DETACH|UMOUNT_NOFOLLOW);return 1;
    }
    return 0;
}
static void unbind_all(int home) {
    DIR *d=opendir("/proc");
    if(!d)return;
    struct dirent *e;
    while((e=readdir(d))){
        int pid=atoi(e->d_name);
        if(pid<=1)continue;
        char path[65];struct stat st;
        snprintf(path,sizeof(path),"/proc/%d",pid);
        if(stat(path,&st))continue;
        for(size_t i=0;i<sizeof(clients)/sizeof(clients[0]);i++){
            if(!app_uid(clients[i].uid) || st.st_uid!=clients[i].uid)continue;
            ino_t ino;
            int ns=appns(pid,clients[i].uid,clients[i].name,&ino);
            if(ns<0)continue;
            if(!setns(ns,CLONE_NEWNS)){
                if(target_status()==1 && umount2(TARGET,MNT_DETACH|UMOUNT_NOFOLLOW))
                    perror("Network detach");
                if(setns(home,CLONE_NEWNS)){perror("Namespace");close(ns);closedir(d);return;}
            }
            close(ns);
        }
    }
    closedir(d);
}
static int send_code(int s,int code) {return transfer(s,&code,4,1);}
static int relay(int sock,int fuse){
    static _Alignas(8) uint8_t buf[LIMIT];
    struct wifi_monitor wifi=watch_wifi();
    fprintf(stderr,"%s\n",wifi.fd>=0?"Wi-Fi events available":"Android network events only");
    struct pollfd pair[]={{fuse,POLLIN,0},{sock,POLLIN,0},{wifi.fd,POLLIN,0}};
    int ready=0;
    while(!quitting) {
        int n=poll(pair,3,-1);
        if(n<0 && errno==EINTR)continue;
        if(n<0 || pair[1].revents || pair[0].revents&(POLLERR|POLLHUP|POLLNVAL))break;
        if(pair[2].revents && changed_wifi(wifi)){fputs("Wi-Fi connection changed\n",stderr);break;}
        if(!(pair[0].revents&POLLIN))continue;
        ssize_t count=read(fuse,buf,sizeof(buf));
        if(count<0 && (errno==EINTR||errno==ENOENT))continue;
        if(count<(ssize_t)sizeof(struct fuse_in_header))break;
        struct fuse_in_header h;
        memcpy(&h,buf,sizeof(h));
        if(h.len!=count)break;
        if(transfer(sock,buf,h.len,1))break;
        if(h.opcode==FUSE_FORGET || h.opcode==FUSE_BATCH_FORGET)continue;
        struct fuse_out_header r;
        if(transfer(sock,&r,sizeof(r),0) || r.unique!=h.unique || r.len<sizeof(r) ||
            r.len>sizeof(buf) || r.error>0 || r.error< -4095 ||
            (r.error && r.len!=sizeof(r)))break;
        memcpy(buf,&r,sizeof(r));
        if(transfer(sock,buf+sizeof(r),r.len-sizeof(r),0))break;
        if(write(fuse,buf,r.len)!=(ssize_t)r.len){
            if(errno==ENOENT) continue;
            perror("FUSE write");break;
        }
        if(!ready&&h.opcode==FUSE_INIT){
            if(r.error || send_code(sock,0))break;
            ready=1;
            puts("READY");fflush(stdout);
        }
        if(h.opcode==FUSE_DESTROY)break;
    }
    if(wifi.fd>=0)close(wifi.fd);
    return ready?0:1;
}
int main(int argc,char **argv) {
    if(argc!=3 || getuid()!=0)return 1;
    if(!load_owners())return 1;
    if(!strcmp(argv[1],"verify") && !strcmp(argv[2],"owners"))return 0;
    if(!access(BASEDIR "/disabled",F_OK) || errno!=ENOENT)return 1;
    for(size_t i=0;i<sizeof(clients)/sizeof(clients[0]);i++) clients[i].uid=owners[FM_ID+i];
    struct sigaction action={.sa_handler=quit};
    sigaction(SIGHUP,&action,NULL);sigaction(SIGTERM,&action,NULL);sigaction(SIGINT,&action,NULL);
    signal(SIGPIPE,SIG_IGN);
    int pid=atoi(argv[1]),status=1,created=0,mounted=0,fuse=-1,target=-1;
    if(!strcmp(argv[2],"view"))return view(pid);
    ino_t ino=0;
    int ns=appns(pid,owners[FM_ID],FM,&ino);
    if(ns<0)return 1;
    if(!strcmp(argv[2],"status"))return setns(ns,CLONE_NEWNS)||target_status()!=1;
    if(strcmp(argv[2],"attach"))return 1;
    int sock=connect_ui();
    if(sock<0)return 1;
    uint8_t mode=0;
    if(transfer(sock,&mode,1,0) || (mode!='R' && mode!='W'))return 1;
    int lock=open(BASEDIR "/net.lock",O_CREAT|O_RDWR|O_CLOEXEC|O_NOFOLLOW,0600);
    // A FUSE transport can finish a little before the old namespace views disappear.
    // Serialize rapid switches without racing the previous helper's rmdir.
    for(int i=0;;i++){
        if(lock>=0 && !flock(lock,LOCK_EX|LOCK_NB))break;
        if(lock<0 || errno!=EWOULDBLOCK || i>=100 || quitting){send_code(sock,-16);return 1;}
        usleep(30000);
    }
    int home=open("/proc/self/ns/mnt",O_RDONLY|O_CLOEXEC);
    if(home<0 || private_status()!=0 || setns(ns,CLONE_NEWNS))goto out;
    target=mountdir(&created);
    if(setns(home,CLONE_NEWNS))return 1;
    if(target<0){perror("Astra directory busy");send_code(sock,-17);goto out;}
    if(mkdir(PRIVATE,0700)&&errno!=EEXIST)goto out;
    struct stat st;
    if(lstat(PRIVATE,&st)||!S_ISDIR(st.st_mode)||st.st_uid!=0||(st.st_mode&077))goto out;
    fuse=open("/dev/fuse",O_RDWR|O_CLOEXEC);
    if(fuse<0){perror("FUSE open");goto out;}
    char opt[256];
    snprintf(opt,sizeof(opt),"fd=%d,rootmode=40000,user_id=0,group_id=0,allow_other,default_permissions,max_read=131072",fuse);
    unsigned long flags=MS_NOSUID|MS_NODEV|MS_NOEXEC|MS_NOATIME|(mode=='R'?MS_RDONLY:0);
    if(mount(SRC,PRIVATE,"fuse",flags,opt)) {perror("FUSE mount");send_code(sock,-1);goto out;}
    mounted=1;
    if(private_status()!=1 || send_code(sock,1))goto out;
    status=relay(sock,fuse);
out:
    if(mounted && home>=0 && viewlock()>=0){
        unlink(BASEDIR "/net.pid");
        unbind_all(home);
        if(private_status()==1 && umount2(PRIVATE,MNT_DETACH|UMOUNT_NOFOLLOW))perror("FUSE detach");
    }
    if(fuse>=0)close(fuse);
    if(created && target>=0 && !setns(ns,CLONE_NEWNS) && target_status()==0){
        struct stat before,after;
        if(!fstat(target,&before)&&!lstat(TARGET,&after)&&before.st_dev==after.st_dev&&before.st_ino==after.st_ino)
            (void)rmdir(TARGET);
    }
    close(sock);
    return status;
}
