// User 0 only. Installation pins package owners. Validate them again before
// joining a mount namespace. Missing optional clients have uid 0 and are skipped.
#ifndef ASTRA_IDENTITIES_H
#define ASTRA_IDENTITIES_H
#include <sys/system_properties.h>
#define BASEDIR "/data/adb/astradrives"
#define APP "com.extra.han.astradrives"
enum { APP_ID, FM_ID, MP_ID, NOTE_ID, WORD_ID, OWNER_COUNT };
static const char *const bs6_names[OWNER_COUNT] = {
    APP, "com.jawon.han.filemanager", "com.jawon.han.media.player",
    "com.selvashc.han.hannotepad", "com.selvas.office.word"
};
static const char *const bs7_names[OWNER_COUNT] = {
    APP, "com.selvashc.filemanager", "com.selvashc.media.player",
    "com.selvashc.notepad", "com.selvashc.office.word"
};
static const char *const *names;
static int select_model(void) {
    char model[PROP_VALUE_MAX], api[PROP_VALUE_MAX];
    if (__system_property_get("ro.product.model", model) <= 0 ||
        __system_property_get("ro.build.version.sdk", api) <= 0) return 0;
    if (!strcmp(api,"31") && (!strcmp(model,"H632B") || !strcmp(model,"H620B")))
        names = bs6_names;
    else if (!strcmp(api,"35") && (!strcmp(model,"H732B") || !strcmp(model,"H740B")))
        names = bs7_names;
    else return 0;
    int fd = open(BASEDIR "/model", O_RDONLY|O_NOFOLLOW|O_CLOEXEC);
    if (fd < 0) return 0;
    char saved[PROP_VALUE_MAX + 2];
    ssize_t n = read(fd, saved, sizeof saved);
    close(fd);
    return n == (ssize_t)strlen(model) + 1 && saved[n-1] == '\n' && !memcmp(saved,model,n-1);
}
static uid_t owners[OWNER_COUNT];
static int app_uid(uid_t id) {return id >= 10000 && id < 20000;}
static int load_owners(void) {
    struct stat st;
    if(lstat(BASEDIR,&st) || !S_ISDIR(st.st_mode) || st.st_uid || (st.st_mode & 077))return 0;
    if(!select_model())return 0;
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
