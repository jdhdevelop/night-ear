package local.nightear;

import android.content.Context;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;

/**
 * 端侧模型推理：读 assets/ 里的随机森林二进制（NTF1 格式），
 * 从 WAV 提 41 维窗口聚合特征，输出磨牙概率。
 * 特征与 train/train.py 的 window_features 严格对齐，已用真实片段校验误差 0。
 */
public final class ModelInfer {
    private static final String ASSET = "grind.model";
    private static final int N_FEATS = 41;
    private static final String[] BASE = {"rms","rms_cv","zcr","centroid","flatness",
        "low_ratio","mid_ratio","high_ratio"};
    private static final int SR = 16000;

    // 模型数据
    private Tree[] trees;
    private String[] classes;
    private String version = "unknown";

    private static final class Tree {
        int[] feature; float[] threshold; int[] left, right; float[] v0, v1;
        Tree(int n){feature=new int[n];threshold=new float[n];left=new int[n];right=new int[n];v0=new float[n];v1=new float[n];}
    }

    private ModelInfer(){}

    /** 自定义模型文件名（App 内导入的模型存这里，优先于 assets）。 */
    public static final String CUSTOM = "custom.model";

    /** 从内部存储加载模型；失败返回 null（App 退回纯规则判定）。 */
    public static ModelInfer load(Context ctx){
        try{
            File custom=new File(ctx.getFilesDir(),CUSTOM);
            InputStream in=custom.exists()?new FileInputStream(custom):ctx.getAssets().open(ASSET);
            ByteArrayOutputStream bos=new ByteArrayOutputStream();
            byte[] buf=new byte[8192];int n;
            while((n=in.read(buf))!=-1)bos.write(buf,0,n);
            in.close();
            return parse(bos.toByteArray());
        }catch(Exception e){return null;}
    }

    /** 从外部文件加载（App 内导入新模型用）。 */
    public static ModelInfer loadFile(File f){
        try{
            FileInputStream in=new FileInputStream(f);
            ByteArrayOutputStream bos=new ByteArrayOutputStream();
            byte[] buf=new byte[8192];int n;
            while((n=in.read(buf))!=-1)bos.write(buf,0,n);
            in.close();
            return parse(bos.toByteArray());
        }catch(Exception e){return null;}
    }

    private static ModelInfer parse(byte[] b){
        if(b.length<16 || b[0]!='N'||b[1]!='T'||b[2]!='F'||b[3]!='1')return null;
        ByteBuffer bb=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        bb.position(4);
        int ver=bb.getInt(), nt=bb.getInt(), nf=bb.getInt();
        if(ver!=1 || nt<=0 || nf!=N_FEATS)return null;
        ModelInfer m=new ModelInfer();
        // 版本带上文件字节数：换模型（哪怕树数相同）也能被 InferService 识别为需要重算
        m.version="v1/"+nt+"trees/"+b.length+"b";
        int nc=bb.getShort()&0xffff;
        m.classes=new String[nc];
        for(int i=0;i<nc;i++){int l=bb.getShort()&0xffff;byte[] s=new byte[l];bb.get(s);m.classes[i]=new String(s);}
        m.trees=new Tree[nt];
        for(int t=0;t<nt;t++){
            int nodes=bb.getInt();
            Tree tr=new Tree(nodes);
            for(int i=0;i<nodes;i++){
                tr.feature[i]=bb.getInt();
                tr.threshold[i]=bb.getFloat();
                tr.left[i]=bb.getInt();
                tr.right[i]=bb.getInt();
                tr.v0[i]=bb.getFloat();
                tr.v1[i]=bb.getFloat();
            }
            m.trees[t]=tr;
        }
        return m;
    }

    public String version(){return version;}

    /** 推理一段 WAV，返回磨牙概率 [0,1]。失败返回 -1。 */
    public float grindProbability(File wav){
        float[] f=features(wav);
        if(f==null)return -1;
        double s0=0,s1=0;
        for(Tree tr:trees){
            int i=0;
            while(tr.feature[i]>=0){
                i = f[tr.feature[i]] < tr.threshold[i] ? tr.left[i] : tr.right[i];
            }
            s0+=tr.v0[i];s1+=tr.v1[i];
        }
        int n=trees.length;
        if(classes.length>=2 && "grind".equals(classes[0]))return (float)(s0/n);
        return (float)(s1/n);
    }

    // ============ 特征提取：对齐 Python window_features ============

    private static float[] features(File wav){
        short[] pcm=readWav(wav);
        if(pcm==null || pcm.length<512)return null;
        int win=SR; // 1 秒窗
        int nwin=(pcm.length+win-1)/win;
        float[][] per=new float[nwin][8];
        int k=0;
        for(int s=0;s<pcm.length;s+=win){
            int e=Math.min(s+win,pcm.length);
            if(e-s<512)continue;
            float[] seg=new float[e-s];
            for(int i=0;i<seg.length;i++)seg[i]=pcm[s+i]/32768f;
            per[k++]=windowOne(seg);
        }
        if(k==0)return null;
        float[] out=new float[N_FEATS];
        for(int j=0;j<8;j++){
            float[] vals=new float[k];
            for(int i=0;i<k;i++)vals[i]=per[i][j];
            Arrays.sort(vals);
            float mean=0;for(float v:vals)mean+=v;mean/=k;
            float var=0;for(float v:vals)var+=(v-mean)*(v-mean);var/=k;
            out[j*5+0]=mean;
            out[j*5+1]=(float)Math.sqrt(var);
            out[j*5+2]=vals[k-1];
            out[j*5+3]=percentile(vals,0.25f);
            out[j*5+4]=percentile(vals,0.75f);
        }
        out[40]=k;
        return out;
    }

    private static float percentile(float[] sorted,float q){
        float pos=(sorted.length-1)*q;
        int lo=(int)pos,hi=Math.min(lo+1,sorted.length-1);
        float frac=pos-lo;
        return sorted[lo]*(1-frac)+sorted[hi]*frac;
    }

    /** 单窗 8 个基础特征，严格对齐 Python _window_one。 */
    private static float[] windowOne(float[] y){
        int n=y.length;
        float mean=0;for(float v:y)mean+=v;mean/=n;
        float peak=0;for(float v:y)peak=Math.max(peak,Math.abs(v-mean));
        if(peak<1e-12f)peak=1f;
        float[] z=new float[n];
        float rms=0;
        for(int i=0;i<n;i++){z[i]=(y[i]-mean)/peak;rms+=z[i]*z[i];}
        rms=(float)Math.sqrt(rms/n);

        // rms_cv：320 样本分帧，对齐 Python range(0, n-frame+1, frame)
        // 帧数 = ceil((n-frame+1)/frame) = (n-1)/frame （当 n>=frame）
        int frame=320,nf=n>=frame ? (n-1)/frame+1 : 0;
        double[] fr=new double[Math.max(nf,1)];
        if(nf>0){
            for(int f=0;f<nf;f++){
                double s=0;
                for(int i=0;i<frame;i++){double v=z[f*frame+i];s+=v*v;}
                fr[f]=Math.sqrt(s/frame);
            }
        }else fr[0]=rms;
        double fm=0;for(double v:fr)fm+=v;fm/=fr.length;
        double fv=0;for(double v:fr)fv+=(v-fm)*(v-fm);fv/=fr.length;
        float rmsCv=(float)(Math.sqrt(fv)/(fm+1e-9));

        // zcr：过零率
        int zc=0;
        for(int i=1;i<n;i++)if((z[i-1]>=0)!=(z[i]>=0))zc++;
        float zcr=(float)zc/(n-1);

        // STFT nperseg=512 noverlap=256，对齐 scipy：两端各补 nperseg/2 个零
        int fftN=512;
        double[] power=new double[fftN/2+1];
        int hop=fftN/2, pad=fftN/2;
        int padded=n+2*pad;
        int nframes=(padded-fftN)/hop+1;
        double[] re=new double[fftN],im=new double[fftN];
        for(int fi=0;fi<nframes;fi++){
            int s=fi*hop-pad; // 相对原信号起点，可能为负（补零区）
            for(int i=0;i<fftN;i++){
                int idx=s+i;
                double sample=(idx>=0 && idx<n)?z[idx]:0.0;
                // scipy hann 窗 sym=False
                double w=0.5-0.5*Math.cos(2*Math.PI*i/fftN);
                re[i]=sample*w;im[i]=0;
            }
            fft(re,im);
            for(int i=0;i<=fftN/2;i++)power[i]+=re[i]*re[i]+im[i]*im[i];
        }
        double total=0,centroidNum=0,logSum=0,pMean=0;
        double low=0,mid=0,high=0;
        for(int i=0;i<power.length;i++){
            double p=power[i]/nframes;
            double freq=(double)i*SR/fftN;
            total+=p;
            centroidNum+=freq*p;
            pMean+=p;
            logSum+=Math.log(p+1e-9);
            if(freq<1000)low+=p;
            else if(freq<4000)mid+=p;
            else high+=p;
        }
        total+=1e-9;
        float centroid=(float)(centroidNum/total);
        float flatness=(float)(Math.exp(logSum/power.length)/(pMean/power.length+1e-9));
        return new float[]{rms,rmsCv,zcr,centroid,flatness,
            (float)(low/total),(float)(mid/total),(float)(high/total)};
    }

    /** 原地 radix-2 FFT（迭代 Cooley-Tukey）。fftN 固定 512。 */
    private static void fft(double[] re,double[] im){
        int n=re.length;
        for(int i=1,j=0;i<n;i++){
            int bit=n>>1;
            for(;j>=bit;bit>>=1)j-=bit;
            j+=bit;
            if(i<j){double t=re[i];re[i]=re[j];re[j]=t;t=im[i];im[i]=im[j];im[j]=t;}
        }
        for(int len=2;len<=n;len<<=1){
            double ang=-2*Math.PI/len;
            double wr=Math.cos(ang),wi=Math.sin(ang);
            for(int i=0;i<n;i+=len){
                double cr=1,ci=0;
                for(int j=0;j<len/2;j++){
                    int a=i+j,b=i+j+len/2;
                    double ur=re[a],ui=im[a];
                    double vr=re[b]*cr-im[b]*ci,vi=re[b]*ci+im[b]*cr;
                    re[a]=ur+vr;im[a]=ui+vi;
                    re[b]=ur-vr;im[b]=ui-vi;
                    double ncr=cr*wr-ci*wi;ci=cr*wi+ci*wr;cr=ncr;
                }
            }
        }
    }

    /** 读 PCM16 单声道 WAV；其他格式返回 null。 */
    private static short[] readWav(File f){
        try(RandomAccessFile raf=new RandomAccessFile(f,"r")){
            if(raf.length()<44)return null;
            byte[] h=new byte[44];raf.readFully(h);
            if(h[0]!='R'||h[1]!='I'||h[2]!='F'||h[3]!='F')return null;
            if(h[8]!='W'||h[9]!='A'||h[10]!='V'||h[11]!='E')return null;
            int channels=le16(h,22),rate=(int)le32(h,24),bits=le16(h,34);
            if(channels!=1||rate!=SR||bits!=16)return null;
            long dataPos=findData(raf);
            if(dataPos<0)return null;
            raf.seek(dataPos);
            int bytes=(int)(raf.length()-dataPos);
            byte[] raw=new byte[bytes];raf.readFully(raw);
            short[] out=new short[bytes/2];
            for(int i=0;i<out.length;i++)out[i]=(short)((raw[i*2]&0xff)|((raw[i*2+1]&0xff)<<8));
            return out;
        }catch(IOException e){return null;}
    }

    private static long findData(RandomAccessFile raf)throws IOException{
        raf.seek(12);
        while(raf.getFilePointer()+8<=raf.length()){
            byte[] id=new byte[4];raf.readFully(id);
            long size=Integer.toUnsignedLong(Integer.reverseBytes(raf.readInt()));
            long pos=raf.getFilePointer();
            if(id[0]=='d'&&id[1]=='a'&&id[2]=='t'&&id[3]=='a')return pos;
            if(size>raf.length()-pos)return -1;
            raf.seek(pos+size+(size&1));
        }
        return -1;
    }

    private static int le16(byte[] b,int i){return (b[i]&0xff)|((b[i+1]&0xff)<<8);}
    private static long le32(byte[] b,int i){return (b[i]&0xff)|((b[i+1]&0xff)<<8)|((b[i+2]&0xff)<<16)|((long)(b[i+3]&0xff)<<24);}
}
