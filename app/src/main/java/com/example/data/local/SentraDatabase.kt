package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.EmergencyType

@Database(
    entities = [
        UserEntity::class,
        RecipientEntity::class,
        EmergencyEntity::class,
        DeliveryLogEntity::class,
        AcknowledgementEntity::class,
        PendingSyncEntity::class,
        EmergencyTemplateEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class SentraDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun recipientDao(): RecipientDao
    abstract fun emergencyDao(): EmergencyDao
    abstract fun deliveryLogDao(): DeliveryLogDao
    abstract fun acknowledgementDao(): AcknowledgementDao
    abstract fun pendingSyncDao(): PendingSyncDao
    abstract fun emergencyTemplateDao(): EmergencyTemplateDao

    companion object {
        private const val DATABASE_NAME = "sentra_campus_emergency.db"

        /**
         * Non-destructive migration adding performance indexes without ever dropping
         * emergency records, delivery audit logs, or consenting recipient lists.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_recipients_campusZone_name` ON `recipients` (`campusZone`, `name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_recipients_activeStatus_smsConsent` ON `recipients` (`activeStatus`, `smsConsent`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_emergencies_createdAt` ON `emergencies` (`createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_emergencies_status_createdAt` ON `emergencies` (`status`, `createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_delivery_logs_attemptedAt` ON `delivery_logs` (`attemptedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_acknowledgements_emergencyId_userId` ON `acknowledgements` (`emergencyId`, `userId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_acknowledgements_acknowledgedAt` ON `acknowledgements` (`acknowledgedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_sync_syncStatus` ON `pending_sync` (`syncStatus`)")
            }
        }

        fun create(context: Context): SentraDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                SentraDatabase::class.java,
                DATABASE_NAME
            )
                .addMigrations(MIGRATION_1_2)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        }

        fun defaultTemplates(): List<EmergencyTemplateEntity> = listOf(
            // English administrator-approved templates
            EmergencyTemplateEntity(
                "tpl_fire_en", EmergencyType.FIRE.code, "en",
                "Fire emergency reported in {location}. Follow the designated evacuation instructions and move to the approved assembly point if the route is safe."
            ),
            EmergencyTemplateEntity(
                "tpl_medical_en", EmergencyType.MEDICAL.code, "en",
                "Medical emergency reported in {location}. Keep corridors clear for campus medical responders and follow instructions from on-duty staff."
            ),
            EmergencyTemplateEntity(
                "tpl_earthquake_en", EmergencyType.EARTHQUAKE.code, "en",
                "Earthquake alert for {location}. Drop, Cover, and Hold On until shaking stops, then evacuate calmly to the designated open assembly point."
            ),
            EmergencyTemplateEntity(
                "tpl_security_en", EmergencyType.SECURITY.code, "en",
                "Security alert in {location}. Move indoors immediately, secure doors, stay away from windows, and await official security instructions."
            ),
            EmergencyTemplateEntity(
                "tpl_gas_en", EmergencyType.GAS_LEAK.code, "en",
                "Gas leakage detected in {location}. Evacuate upwind immediately. Do not operate electrical switches or open flames."
            ),
            EmergencyTemplateEntity(
                "tpl_electrical_en", EmergencyType.ELECTRICAL.code, "en",
                "Electrical hazard reported in {location}. Stay clear of electrical panels and wet surfaces. Evacuate via dry marked corridors."
            ),
            EmergencyTemplateEntity(
                "tpl_evacuation_en", EmergencyType.EVACUATION.code, "en",
                "Immediate evacuation ordered for {location}. Leave non-essential items, use marked staircases only, and assemble at the designated assembly point."
            ),
            EmergencyTemplateEntity(
                "tpl_other_en", EmergencyType.OTHER.code, "en",
                "Campus emergency advisory for {location}. Follow official safety instructions from campus security and faculty wardens immediately."
            ),
            // Hindi administrator-approved templates
            EmergencyTemplateEntity(
                "tpl_fire_hi", EmergencyType.FIRE.code, "hi",
                "{location} में आग की आपात स्थिति की सूचना है। निर्धारित निकासी निर्देशों का पालन करें और सुरक्षित मार्ग से अनुमोदित असेंबली पॉइंट पर जाएं।"
            ),
            EmergencyTemplateEntity(
                "tpl_medical_hi", EmergencyType.MEDICAL.code, "hi",
                "{location} में चिकित्सा आपातकाल की सूचना है। चिकित्सा टीम के लिए गलियारे खाली रखें और स्टाफ के निर्देशों का पालन करें।"
            ),
            EmergencyTemplateEntity(
                "tpl_earthquake_hi", EmergencyType.EARTHQUAKE.code, "hi",
                "{location} के लिए भूकंप अलर्ट। झुकें, सिर ढकें और कंपन रुकने तक पकड़े रहें, फिर शांत रहकर खुले असेंबली पॉइंट पर निकलें।"
            ),
            EmergencyTemplateEntity(
                "tpl_security_hi", EmergencyType.SECURITY.code, "hi",
                "{location} में सुरक्षा अलर्ट। तुरंत सुरक्षित कमरे में जाएं, दरवाजे बंद करें, खिड़कियों से दूर रहें और आधिकारिक निर्देशों की प्रतीक्षा करें।"
            ),
            EmergencyTemplateEntity(
                "tpl_gas_hi", EmergencyType.GAS_LEAK.code, "hi",
                "{location} में गैस रिसाव की सूचना है। तुरंत खुली हवा में बाहर निकलें। बिजली के स्विच या आग का उपयोग न करें।"
            ),
            EmergencyTemplateEntity(
                "tpl_electrical_hi", EmergencyType.ELECTRICAL.code, "hi",
                "{location} में विद्युत खतरा है। बिजली के पैनल और गीले फर्श से दूर रहें तथा सुरक्षित मार्ग से बाहर निकलें।"
            ),
            EmergencyTemplateEntity(
                "tpl_evacuation_hi", EmergencyType.EVACUATION.code, "hi",
                "{location} के लिए तत्काल निकासी आदेश। केवल चिह्नित सीढ़ियों का उपयोग करें और निर्धारित असेंबली पॉइंट पर एकत्रित हों।"
            ),
            EmergencyTemplateEntity(
                "tpl_other_hi", EmergencyType.OTHER.code, "hi",
                "{location} के लिए कैंपस आपातकालीन सलाह। कृपया सुरक्षा कर्मियों और फैकल्टी के आधिकारिक निर्देशों का तुरंत पालन करें।"
            )
        )

        /**
         * Initial prototype test slots with NO generated/fake phone numbers.
         * Administrators manually enter consenting teammates' +91 numbers before SMS testing.
         */
        fun defaultPrototypeRecipients(): List<RecipientEntity> = listOf(
            RecipientEntity(
                recipientId = "rec_demo_student_1",
                name = "Test Student 1",
                phoneNumber = "",
                role = "STUDENT",
                campusZone = "IIST Block A",
                smsConsent = false,
                activeStatus = true
            ),
            RecipientEntity(
                recipientId = "rec_demo_student_2",
                name = "Test Student 2",
                phoneNumber = "",
                role = "STUDENT",
                campusZone = "IIST Block A",
                smsConsent = false,
                activeStatus = true
            ),
            RecipientEntity(
                recipientId = "rec_demo_faculty_1",
                name = "Test Faculty 1",
                phoneNumber = "",
                role = "FACULTY",
                campusZone = "Block B",
                smsConsent = false,
                activeStatus = true
            )
        )
    }
}
