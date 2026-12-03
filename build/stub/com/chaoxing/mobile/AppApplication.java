package com.chaoxing.mobile;

/**
 * 【仅编译期使用的桩类】—— 不会被打进 dex。
 *
 * KsnBoot 需要继承 com.chaoxing.mobile.AppApplication，但那个类只存在于学通的
 * 14 个脱壳 dex 里。编译期提供这个同名空壳即可让 javac 通过；d8 时用 --classpath
 * 传入（不进产物），运行期由 APK 里真实的 AppApplication 完成链接。
 *
 * 关键点：真正运行时的父类链是
 *   com.ka.ksn.KsnBoot  ->  com.chaoxing.mobile.AppApplication
 *                       ->  bin.mt.signature.KillerApplication485  (签名校验，保留)
 *                       ->  ... -> android.app.Application
 * 所以签名校验逻辑完全不受影响。
 */
public class AppApplication extends android.app.Application {
}
