// User 0 only. Installation pins package owners. Validate them again before
// joining a mount namespace. Missing optional clients have uid 0 and are skipped.
#ifndef ASTRA_IDENTITIES_H
#define ASTRA_IDENTITIES_H
#define BASEDIR "/data/adb/astradrives"
#define APP "com.extra.han.astradrives"
#define FM "com.jawon.han.filemanager"
#define MP "com.jawon.han.media.player"
#define NOTE "com.selvashc.han.hannotepad"
#define WORD "com.selvas.office.word"
enum { APP_ID, FM_ID, MP_ID, NOTE_ID, WORD_ID, OWNER_COUNT };
static uid_t owners[OWNER_COUNT];
static int app_uid(uid_t id) {return id >= 10000 && id < 20000;}
static int load_owners(void) {
    static const char *const names[]={APP,FM,MP,NOTE,WORD};
    struct stat st;
    if(lstat(BASEDIR,&st) || !S_ISDIR(st.st_mode) || st.st_uid || (st.st_mode & 077))return 0;
    int fd=open(BASEDIR "/owners",O_RDONLY|O_NOFOLLOW|O_CLOEXEC);
    if(fd<0)return 0;
    if(fstat(fd,&st) || !S_ISREG(st.st_mode) || st.st_uid || (st.st_mode & 077)) {close(fd);return 0;}
    FILE *f=fdopen(fd,"r");
    if(!f){close(fd);return 0;}
    int n=fscanf(f,"%u %u %u %u %u",owners,owners+1,owners+2,owners+3,owners+4);
    fclose(f);
    if(n!=OWNER_COUNT)return 0;
    for(int i=0;i<OWNER_COUNT;i++){
        if(!owners[i] && i>=NOTE_ID)continue;
        if(!app_uid(owners[i]))return 0;
        for(int j=0;j<i;j++)if(owners[j]==owners[i])return 0;
        char data[128];
        snprintf(data,sizeof(data),"/data/user/0/%s",names[i]);
        if(lstat(data,&st) || !S_ISDIR(st.st_mode) || st.st_uid!=owners[i]){
            if(i<NOTE_ID)return 0;
            owners[i]=0;
        }
    }
    return 1;
}
#endif
