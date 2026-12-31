#include <jni.h>
#include "llama.h"
#include <atomic>
#include <string>
#include <vector>
#include <algorithm>
#include <memory>
static std::atomic_bool stopped(false);

extern "C" JNIEXPORT void JNICALL Java_ai_uai_mobile_Main_cancel(JNIEnv*, jobject) {
    stopped = true;
}

extern "C" JNIEXPORT jint JNICALL Java_ai_uai_mobile_Main_infer(
        JNIEnv *env, jobject self, jstring file, jbyteArray prompt, jint window, jint threads) {
    stopped = false;
    static const bool initialized = [](){ llama_backend_init(); return true; }();
    (void) initialized;
    const char *path = env->GetStringUTFChars(file,nullptr);
    auto mp=llama_model_default_params();
    mp.n_gpu_layers=0;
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
    std::unique_ptr<llama_context,decltype(&llama_free)> ctx(
        llama_init_from_model(model.get(),cp),llama_free);
    if(!ctx) return -3;
    for(int i=0;i<n;i+=128){
        if(stopped) return 0;
        if(llama_decode(ctx.get(),llama_batch_get_one(ids.data()+i,std::min(128,n-i)))) return -3;
    }
    std::unique_ptr<llama_sampler,decltype(&llama_sampler_free)> sampler(
        llama_sampler_init_greedy(),llama_sampler_free);
    auto emit=env->GetMethodID(env->GetObjectClass(self),"piece","([BII)V");
    const int limit=std::min(512,window-n);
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
