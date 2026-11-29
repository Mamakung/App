# SmartScheduler — กฎ R8 สำหรับรุ่น release (ย่อและสับชื่อโค้ด ให้อ่านย้อนจาก APK ยาก)

# บรรทัดใน stack trace ยังตรง (ชื่อไฟล์ถูกซ่อน)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod

# ชื่อค่าใน enum ถูกเก็บลง SharedPreferences / ไฟล์สำรอง (valueOf ด้วยชื่อ) ห้ามเปลี่ยนชื่อ
-keepclassmembers enum com.example.smartscheduler.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ตารางฐานข้อมูล (Room) — คงไว้ทั้งหมด กันการกู้คืน/ย้ายข้อมูลเพี้ยน
-keep class com.example.smartscheduler.data.local.entity.** { *; }

# kotlinx.serialization (JSON ของ AI อ่านตาราง / อัปเดต / ไฟล์สำรอง)
-keepclassmembers @kotlinx.serialization.Serializable class com.example.smartscheduler.** {
    static ** Companion;
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.example.smartscheduler.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.smartscheduler.**$$serializer { *; }

# ไลบรารีที่มีในโปรเจกต์แต่ไม่ได้ใช้แล้ว ไม่ต้องเตือน
-dontwarn retrofit2.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# งานเบื้องหลัง (WorkManager เก็บชื่อคลาสไว้ในฐานข้อมูลของมัน) ชื่อต้องเหมือนเดิมทุกรุ่น
-keep class * extends androidx.work.ListenableWorker { *; }
