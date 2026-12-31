#include <jni.h>
#include "llama.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include <android/log.h>
#include <mutex>
#include <atomic>
#include <string>
#include <vector>
#include <algorithm>
#include <memory>
static std::atomic_bool stopped(false);
static std::mutex session;

static void init() {
    static const bool ready=[](){setenv("GGML_VK_DISABLE_F16","1",1);setenv("GGML_VK_DISABLE_INTEGER_DOT_PRODUCT","1",1);setenv("GGML_VK_DISABLE_FUSION","1",1);setenv("GGML_VK_DISABLE_MMVQ","1",1);llama_backend_init();return true;}();
    (void)ready;
}

static ggml_backend_dev_t gpuDevice(){
    for(size_t i=0;i<ggml_backend_dev_count();++i){
        auto d=ggml_backend_dev_get(i);
        if(ggml_backend_dev_type(d)==GGML_BACKEND_DEVICE_TYPE_GPU || ggml_backend_dev_type(d)==GGML_BACKEND_DEVICE_TYPE_IGPU)return d;
    }
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL Java_ai_uai_mobile_Main_cancel(JNIEnv*, jobject) {
    stopped = true;
}

extern "C" JNIEXPORT jint JNICALL Java_ai_uai_mobile_Main_infer(
        JNIEnv *env, jobject self, jstring file, jbyteArray prompt, jint window, jint threads,
        jint layers, jint maxOutput, jstring projector, jbyteArray image) try {
    std::lock_guard<std::mutex> guard(session);
    stopped = false;
    init();
    ggml_backend_dev_t devices[]={layers?gpuDevice():nullptr,nullptr};
    if(layers && !devices[0])return -4;
    if(layers)__android_log_print(ANDROID_LOG_INFO,"UAI","GPU: %s layers: %d",ggml_backend_dev_description(devices[0]),layers);
    const char *path = env->GetStringUTFChars(file,nullptr);
    auto mp=llama_model_default_params();
    mp.devices=devices;
    const llama_model_tensor_buft_override hybrid[]={{".*",ggml_backend_cpu_buffer_type()},{nullptr,nullptr}};
    // Adreno drivers can reject K-quant shaders. Keep weights on CPU and offload attention.
    if(layers && std::string(ggml_backend_dev_description(devices[0])).find("Adreno")!=std::string::npos)
        mp.tensor_buft_overrides=hybrid;
    mp.n_gpu_layers=layers;
    mp.progress_callback=[](float,void*){return !stopped.load();};
    std::unique_ptr<llama_model,decltype(&llama_model_free)> model(
        llama_model_load_from_file(path,mp),llama_model_free);
    env->ReleaseStringUTFChars(file,path);
    if(!model) return -1;
    const auto *vocab=llama_model_get_vocab(model.get());
    std::string text(env->GetArrayLength(prompt),' ');
    env->GetByteArrayRegion(prompt,0,text.size(),reinterpret_cast<jbyte*>(text.data()));
    std::vector<llama_token> ids(window);
    int n=llama_tokenize(vocab,text.data(),text.size(),ids.data(),window,false,true);
    if(n<=0 || n+64>=window) return -2;
    auto cp=llama_context_default_params();
    cp.n_ctx=window;
    cp.n_batch=128;
    cp.n_ubatch=128;
    cp.n_threads=cp.n_threads_batch=threads;
    cp.offload_kqv=layers>0;
    std::unique_ptr<llama_context,decltype(&llama_free)> ctx(
        llama_init_from_model(model.get(),cp),llama_free);
    if(!ctx) return -3;
    if(image && projector){
        auto params=mtmd_context_params_default();
        params.use_gpu=false;
        params.n_threads=threads;
        const char *proj=env->GetStringUTFChars(projector,nullptr);
        std::unique_ptr<mtmd_context,decltype(&mtmd_free)> vision(
                mtmd_init_from_file(proj,model.get(),params),mtmd_free);
        env->ReleaseStringUTFChars(projector,proj);
        if(!vision)return -5;
        std::vector<unsigned char> data(env->GetArrayLength(image));
        env->GetByteArrayRegion(image,0,data.size(),reinterpret_cast<jbyte*>(data.data()));
        std::unique_ptr<mtmd_bitmap,decltype(&mtmd_bitmap_free)> bitmap(
              mtmd_helper_bitmap_init_from_buf(vision.get(),data.data(),data.size()),mtmd_bitmap_free);
        if(!bitmap)return -5;
        const mtmd_bitmap *pic=bitmap.get();
        std::unique_ptr<mtmd_input_chunks,decltype(&mtmd_input_chunks_free)> chunks(
               mtmd_input_chunks_init(),mtmd_input_chunks_free);
        mtmd_input_text question{text.c_str(),true,true};
        if(mtmd_tokenize(vision.get(),chunks.get(),&question,&pic,1))return -5;
        if(mtmd_helper_get_n_tokens(chunks.get())+64>=size_t(window))return -2;
        if(stopped)return 0;
        llama_pos past=0;
        if(mtmd_helper_eval_chunks(vision.get(),ctx.get(),chunks.get(),0,0,128,true,&past))return -5;
        n=past;
    }else for(int i=0;i<n;i+=128){
        if(stopped) return 0;
        if(llama_decode(ctx.get(),llama_batch_get_one(ids.data()+i,std::min(128,n-i)))) return -3;
    }
    std::unique_ptr<llama_sampler,decltype(&llama_sampler_free)> sampler(
        llama_sampler_init_greedy(),llama_sampler_free);
    auto emit=env->GetMethodID(env->GetObjectClass(self),"piece","([BII)V");
    const int limit=std::min(int(maxOutput),window-n);
    for(int j=0;j<limit && !stopped;j++){
        llama_token id=llama_sampler_sample(sampler.get(),ctx.get(),-1);
        if(llama_vocab_is_eog(vocab,id)) return 0;
        char bytes[2048];
        int len=llama_token_to_piece(vocab,id,bytes,sizeof(bytes),0,false);
        if(len<0) return -3;
        auto buf=env->NewByteArray(len);
        env->SetByteArrayRegion(buf,0,len,reinterpret_cast<jbyte*>(bytes));
        env->CallVoidMethod(self,emit,buf,j+1,n);
        env->DeleteLocalRef(buf);
        if(env->ExceptionCheck())return -3;
        if(j+1<limit && llama_decode(ctx.get(),llama_batch_get_one(&id,1)))return -3;
    }
    return stopped?0:1;
}
catch(const std::exception &e){auto fn=env->GetMethodID(env->GetObjectClass(self),"backendError","(Ljava/lang/String;)V");env->CallVoidMethod(self,fn,env->NewStringUTF(e.what()));return -4;}

