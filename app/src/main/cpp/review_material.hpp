#pragma once
// Shared verbatim by the opt-in game build and the two-camera art review player.
// This pass only sees opaque scenery. Signs, hands, UI and warnings are not relit.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>
namespace finish {
constexpr char vs[]=R"GLSL(
layout(location=0) in vec3 aPosition;
layout(location=1) in vec4 aColor;
uniform mat4 uMvp;
uniform vec3 uOrigin;
out vec4 vColor;
out vec3 vPoint;
void main(){
    gl_Position=uMvp*vec4(aPosition,1.);
    vPoint=aPosition+uOrigin;
    vColor=aColor;
}
)GLSL";
constexpr char fs[]=R"GLSL(
in vec4 vColor;
in vec3 vPoint;
uniform vec3 uEye;
uniform sampler2D uFinish;
uniform float uAmount;
out vec4 outColor;
vec3 linearize(vec3 c){
    return mix(c/12.92,pow((c+.055)/1.055,vec3(2.4)),step(vec3(.04045),c));
}
void main(){
    vec3 c=linearize(vColor.rgb);
    if(uAmount<=0.){outColor=vec4(c,vColor.a);return;}
    vec3 dp=cross(dFdx(vPoint),dFdy(vPoint));
    vec3 n=dp*inversesqrt(max(dot(dp,dp),1.e-25));
    vec3 e=normalize(uEye-vPoint);
    vec3 a=abs(n);
    // An orthogonal basis for each section face. When the player moves, the
    // cached offset and current slice origin cancel for static architecture.
    bool horizontal=a.y>.84;
    vec3 right=horizontal?vec3(1,0,0):normalize(cross(vec3(0,1,0),n));
    vec3 up=horizontal?vec3(0,0,1):cross(n,right);
    vec2 p=vec2(dot(right,vPoint),dot(up,vPoint));
    vec4 t=texture(uFinish,p*.615);
    // Tiny aggregate and shallow lines, all filtered before reconstruction.
    vec2 bump=(t.rg*2.-1.)*.185;
    float value=max(vColor.r,max(vColor.g,vColor.b));
    float chroma=value-min(vColor.r,min(vColor.g,vColor.b));
    float neutral=(1.-smoothstep(.065,.21,chroma))*smoothstep(.13,.39,value)*(1.-smoothstep(.915,.993,value));
    float wall=1.-smoothstep(.52,.85,a.y);
    float lower=(1.-smoothstep(.12,1.84,vPoint.y))*wall;
    vec3 col=mix(vec3(.79,.958,1.03),vec3(1.17,1.035,.84),smoothstep(-.8,.92,n.x+n.z*.69));
    col=mix(col,vec3(.57,.83,.90),lower*.79);
    col=mix(col,vec3(.64,.802,.88),a.y*.81);
    col*=.939+.114*t.b+.062*(t.a-.5);
    // Satin panels catch a broad softbox, with cool bounce at the foot of walls.
    vec3 N=normalize(n+bump.x*right+bump.y*up);
    vec3 key=normalize(vec3(-.44,.80,.43));
    float sun=dot(N,key)-dot(n,key);
    float ground=mix(.68,1.,smoothstep(.01,.46,vPoint.y));
    float wash=.86+.24*smoothstep(.0,2.64,vPoint.y);
    float h=dot(N,normalize(key+e));
    float spec=pow(max(0.,h),24.);
    vec3 r=reflect(-e,N);
    float strip=exp(-abs(r.y-.41)*8.)*(.23+.52*max(r.z,.0));
    float pane=max(0.,1.-abs(r.x-.39)*1.35)*smoothstep(.17,.38,r.y);
    strip+=pane*pane*.88;
    float graze=pow(1.-clamp(dot(N,e),0.,1.),3.);
    vec3 lit=c*col*(1.+sun*.72)*mix(1.,ground*wash,wall);
    lit+=vec3(.72,.86,.98)*(.154*spec+.12*strip+.091*graze)*(.86+.41*t.a);
    outColor=vec4(mix(c,lit,neutral*uAmount),vColor.a);
}
)GLSL";
// Generate a seamless, deterministic RG tangent-space normal + B pigment + A roughness map.
// No per-frame noise or screen-space coordinates, even during head tracking.
inline GLuint tile(){
    constexpr int n=512;
    std::vector<uint8_t> pixels(n*n*4);
    std::vector<float> h(n*n),color(n*n);
    auto noise=[](int x,int y,int m){
        uint32_t a=uint32_t(x&(m-1))*0x9e3779b9u+uint32_t(y&(m-1))*0x7f4a7c15u;
        a=(a^(a>>16))*0x7feb352du;a=(a^(a>>15))*0x846ca68bu;
        return float((a^(a>>16))&65535)/65535.f-.5f;
    };
    for(int j=0;j<n;++j)for(int i=0;i<n;++i){
        float sum=0;
        for(int m=4;m<=n;m*=2){
            float u=float(i*m)/n,v=float(j*m)/n;
            int x=int(u),y=int(v);
            u-=x; v-=y;u=u*u*(3-2*u);v=v*v*(3-2*v);
            float a=noise(x,y,m)*(1-u)+noise(x+1,y,m)*u;
            float b=noise(x,y+1,m)*(1-u)+noise(x+1,y+1,m)*u;
            sum+=(a+(b-a)*v)*(m<=32?.82f:.42f);
        }
        color[j*n+i]=sum;
        h[j*n+i]=sum*.37f+noise(i,j,n)*.17f+noise(i/6,j,n)*.093f;
    }
    auto px=[](float value){return uint8_t(std::clamp(value*255.f,0.f,255.f)+.5f);};
    auto get=[&](int x,int y){return h[(y&(n-1))*n+(x&(n-1))];};
    for(int j=0;j<n;++j)for(int i=0;i<n;++i){
        int k=j*n+i;
        pixels[k*4]=px(.5f+.66f*(get(i-1,j)-get(i+1,j)));
        pixels[k*4+1]=px(.5f+.66f*(get(i,j-1)-get(i,j+1)));
        pixels[k*4+2]=px(.5f+.38f*color[k]);
        pixels[k*4+3]=px(.54f+get(i,j)*.62f);
    }
    GLuint tex=0;
    glGenTextures(1,&tex);glBindTexture(GL_TEXTURE_2D,tex);
    glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,n,n,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels.data());
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR_MIPMAP_LINEAR);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
    glGenerateMipmap(GL_TEXTURE_2D);
    return tex;
}
}
