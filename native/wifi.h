// Listen for wlan0 association changes only while a place is mounted.
// No location permission, reading link addresses, network sweep or periodic wakeups.
#ifndef ASTRA_WIFI_H
#define ASTRA_WIFI_H
#include <linux/netlink.h>
#include <linux/genetlink.h>
#include <linux/nl80211.h>
#include <net/if.h>

struct wifi_monitor {int fd; uint32_t index; uint16_t family;};
struct span {const uint8_t *p; size_t length;};
static int take_attr(struct span *input,struct span *data) {
    if(input->length<NLA_HDRLEN)return -1;
    struct nlattr attr;
    memcpy(&attr,input->p,sizeof(attr));
    size_t used=NLA_ALIGN(attr.nla_len);
    if(attr.nla_len<NLA_HDRLEN || used>input->length)return -1;
    data->p=input->p+NLA_HDRLEN;
    data->length=attr.nla_len-NLA_HDRLEN;
    input->p+=used;input->length-=used;
    return attr.nla_type&NLA_TYPE_MASK;
}
static int lookup_group(struct span fields,uint32_t *group){
    int type;
    struct span data,entry,value;
    while((type=take_attr(&fields,&data))>=0) {
        if(type!=CTRL_ATTR_MCAST_GROUPS)continue;
        while(take_attr(&data,&entry)>=0) {
            int match=0; uint32_t gid=0;
            while((type=take_attr(&entry,&value))>=0){
                if(type==CTRL_ATTR_MCAST_GRP_NAME && value.length==sizeof("mlme") &&
                    !memcmp(value.p,"mlme",sizeof("mlme")))match=1;
                if(type==CTRL_ATTR_MCAST_GRP_ID && value.length==4)memcpy(&gid,value.p,4);
            }
            if(match && gid){*group=gid;return 0;}
        }
    }
    return -1;
}
static struct wifi_monitor watch_wifi(void) {
    struct wifi_monitor mon={.fd=-1,.index=if_nametoindex("wlan0")};
    if(!mon.index)return mon;
    int s=socket(AF_NETLINK,SOCK_RAW|SOCK_CLOEXEC,NETLINK_GENERIC);
    if(s<0)return mon;
    struct sockaddr_nl local={.nl_family=AF_NETLINK},kernel={.nl_family=AF_NETLINK};
    struct {
        struct nlmsghdr h;
        struct genlmsghdr cmd;
        struct nlattr attr;
        char name[NLA_ALIGN(sizeof("nl80211"))];
    } request={
        .h={.nlmsg_len=sizeof(request),.nlmsg_type=GENL_ID_CTRL,.nlmsg_flags=NLM_F_REQUEST,.nlmsg_seq=1},
        .cmd={.cmd=CTRL_CMD_GETFAMILY,.version=1},
        .attr={.nla_type=CTRL_ATTR_FAMILY_NAME,.nla_len=NLA_HDRLEN+sizeof("nl80211")},
        .name="nl80211"
    };
    if(bind(s,(struct sockaddr *)&local,sizeof(local)) ||
       sendto(s,&request,sizeof(request),0,(struct sockaddr *)&kernel,sizeof(kernel))!=(ssize_t)sizeof(request))goto fail;
    struct pollfd descriptor={s,POLLIN,0};
    if(poll(&descriptor,1,750)<=0)goto fail;
    _Alignas(8) uint8_t buf[32768];
    struct sockaddr_nl sender={0};
    socklen_t len=sizeof(sender);
    ssize_t bytes=recvfrom(s,buf,sizeof(buf),MSG_DONTWAIT,(struct sockaddr *)&sender,&len);
    if(bytes<(ssize_t)(NLMSG_HDRLEN+GENL_HDRLEN) || sender.nl_pid!=0)goto fail;
    struct nlmsghdr *h=(struct nlmsghdr *)buf;
    if(!NLMSG_OK(h,bytes)||h->nlmsg_type!=GENL_ID_CTRL||h->nlmsg_seq!=1)goto fail;
    struct span attrs={buf+NLMSG_HDRLEN+GENL_HDRLEN,h->nlmsg_len-NLMSG_HDRLEN-GENL_HDRLEN};
    uint32_t group=0;
    if(lookup_group(attrs,&group)<0)goto fail;
    struct span field;int type;
    while((type=take_attr(&attrs,&field))>=0)
        if(type==CTRL_ATTR_FAMILY_ID && field.length==2)memcpy(&mon.family,field.p,2);
    if(!mon.family || setsockopt(s,SOL_NETLINK,NETLINK_ADD_MEMBERSHIP,&group,sizeof(group)))goto fail;
    mon.fd=s;
    return mon;
fail:
    close(s);
    return mon;
}
static int changed_wifi(struct wifi_monitor m) {
    _Alignas(8) uint8_t buf[32768];
    struct sockaddr_nl sender={0};
    socklen_t len=sizeof(sender);
    ssize_t n=recvfrom(m.fd,buf,sizeof(buf),MSG_DONTWAIT,(struct sockaddr *)&sender,&len);
    if(n<=0)return n==0||(errno!=EAGAIN&&errno!=EINTR);
    if(sender.nl_pid!=0)return 0;
    for(struct nlmsghdr *h=(struct nlmsghdr*)buf;NLMSG_OK(h,n);h=NLMSG_NEXT(h,n)){
        if(h->nlmsg_type!=m.family || h->nlmsg_len<NLMSG_HDRLEN+GENL_HDRLEN)continue;
        struct genlmsghdr *g=NLMSG_DATA(h);
        if(g->cmd!=NL80211_CMD_ROAM && g->cmd!=NL80211_CMD_DISCONNECT && g->cmd!=NL80211_CMD_CONNECT)continue;
        struct span attrs={(uint8_t*)g+GENL_HDRLEN,h->nlmsg_len-NLMSG_HDRLEN-GENL_HDRLEN},data;
        int type;
        while((type=take_attr(&attrs,&data))>=0)
            if(type==NL80211_ATTR_IFINDEX && data.length==4 && !memcmp(data.p,&m.index,4))return 1;
    }
    return 0;
}
#endif
