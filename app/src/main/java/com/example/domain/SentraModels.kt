package com.example.domain

import androidx.compose.runtime.Immutable

enum class UserRole(val displayName: String) {
    ADMIN("Admin / Operator"),
    FACULTY("Faculty / Staff"),
    STUDENT("Student")
}

enum class EmergencyType(
    val code: String,
    val displayName: String,
    val hindiName: String,
    val defaultSeverity: EmergencySeverity
) {
    FIRE("FIRE", "Fire Emergency", "अग्नि आपातकाल", EmergencySeverity.CRITICAL),
    MEDICAL("MEDICAL", "Medical Emergency", "चिकित्सा आपातकाल", EmergencySeverity.HIGH),
    EARTHQUAKE("EARTHQUAKE", "Earthquake", "भूकंप", EmergencySeverity.CRITICAL),
    SECURITY("SECURITY", "Security Emergency", "सुरक्षा खतरा", EmergencySeverity.CRITICAL),
    GAS_LEAK("GAS_LEAK", "Gas Leakage", "गैस रिसाव", EmergencySeverity.CRITICAL),
    ELECTRICAL("ELECTRICAL", "Electrical Hazard", "विद्युत खतरा", EmergencySeverity.HIGH),
    EVACUATION("EVACUATION", "Building Emergency", "सामान्य निकासी", EmergencySeverity.HIGH),
    OTHER("OTHER", "Other Emergency", "अन्य आपातकाल", EmergencySeverity.MEDIUM);

    companion object {
        fun fromCode(code: String): EmergencyType =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) || it.displayName.equals(code, ignoreCase = true) }
                ?: OTHER
    }
}

enum class EmergencySeverity(val label: String) {
    CRITICAL("CRITICAL"),
    HIGH("HIGH"),
    MEDIUM("MODERATE")
}

enum class OperatingMode(val label: String, val shortLabel: String) {
    ONLINE("Mode A: Online (Cloud Push + Sync)", "ONLINE"),
    LOCAL_WIFI("Mode D: Local Wi-Fi LAN (WebSocket)", "LOCAL WI-FI"),
    OFFLINE_CELLULAR_SMS("Mode B: Offline Internet — SIM SMS Fallback", "SMS FALLBACK"),
    NO_NETWORK("Mode C: No Communication Network", "NO NETWORK")
}

enum class DeliveryChannel(val label: String) {
    CLOUD_PUSH("Firebase / Cloud Push"),
    LOCAL_WIFI("Local Wi-Fi WebSocket"),
    SIM_SMS("SIM Cellular SMS"),
    MANUAL_SMS("Manual SMS App"),
    LOCAL_QUEUE("Local Pending Queue")
}

enum class BackendMode(val label: String) {
    AWS_CLOUD("AWS Cloud Mode"),
    LOCAL_PROTOTYPE("Local Prototype Mode")
}

enum class ManualTestChannel(val label: String) {
    FIREBASE_PUSH("Test Firebase Push"),
    LOCAL_WIFI("Test Local Wi-Fi"),
    SIM_SMS("Test SMS")
}

@Immutable
data class LocalServerStatus(
    val isReachable: Boolean = false,
    val isRegistered: Boolean = false,
    val isWebSocketConnected: Boolean = false,
    val firebaseReady: Boolean = false,
    val registeredDevicesCount: Int = 0,
    val registeredStudentsCount: Int = 0,
    val maxTestDevices: Int = 5,
    val authenticatedRole: String = "",
    val statusMessage: String = "Not tested",
    val lastCheckedMillis: Long = 0L
)

@Immutable
data class LocalIncidentAckSummary(
    val incidentId: String,
    val registeredStudents: Int,
    val acknowledgedSafe: Int,
    val awaitingResponse: Int
)

enum class DeliveryStatus(val label: String) {
    PENDING("Pending"),
    SENDING("Sending"),
    CLOUD_ACCEPTED("Cloud Request Accepted"),
    PUSH_RECEIPT_CONFIRMED("Push Receipt Confirmed"),
    SMS_SENT("SMS Sent"),
    SMS_DELIVERED_CONFIRMED("SMS Delivered — Carrier Confirmed"),
    DELIVERY_UNCONFIRMED("Delivery Confirmation Unavailable"),
    FAILED("Failed")
}

enum class EmergencyStatus(val label: String) {
    ACTIVE("ACTIVE"),
    PENDING_NETWORK("PENDING NETWORK"),
    RESOLVED("ALL CLEAR")
}

enum class SyncStatus(val label: String) {
    PENDING("Queued Locally"),
    SYNCED("Synchronized"),
    SMS_CONFIRMED("Confirmed via SIM SMS"),
    FAILED("Sync Failed")
}

enum class CloudConnectionState(val label: String) {
    NOT_CONFIGURED("Not Configured"),
    AUTH_REQUIRED("Sign In Required"),
    CONNECTED("Connected"),
    UNREACHABLE("Unreachable")
}

@Immutable
data class SimSubscriptionOption(
    val subscriptionId: Int,
    val displayName: String,
    val carrierName: String,
    val slotIndex: Int
)

@Immutable
data class SimStatus(
    val hasTelephonyHardware: Boolean = false,
    val simReady: Boolean = false,
    val isAirplaneMode: Boolean = false,
    val carrierName: String = "Unknown",
    val activeSmsSubscriptionId: Int = -1,
    val simSlotCount: Int = 0,
    val availableSubscriptions: List<SimSubscriptionOption> = emptyList(),
    val cellularServiceAvailable: Boolean = false,
    val cellularStatusLabel: String = "Unknown"
)

@Immutable
data class ConnectivitySnapshot(
    val isInternetAvailable: Boolean = false,
    val transportLabel: String = "None",
    val isWifiConnected: Boolean = false,
    val isCellularDataConnected: Boolean = false,
    val simStatus: SimStatus = SimStatus(),
    val cloudState: CloudConnectionState = CloudConnectionState.NOT_CONFIGURED,
    val operatingMode: OperatingMode = OperatingMode.NO_NETWORK,
    val checkedAtMillis: Long = 0L
) {
    /**
     * Compares effective connectivity/SIM/cloud state while ignoring [checkedAtMillis]
     * so unchanged network callbacks do not trigger redundant UI recompositions.
     */
    fun hasSameNetworkState(other: ConnectivitySnapshot): Boolean =
        isInternetAvailable == other.isInternetAvailable &&
            transportLabel == other.transportLabel &&
            isWifiConnected == other.isWifiConnected &&
            isCellularDataConnected == other.isCellularDataConnected &&
            simStatus == other.simStatus &&
            cloudState == other.cloudState &&
            operatingMode == other.operatingMode
}

@Immutable
data class AuthSession(
    val userId: String,
    val displayName: String,
    val role: UserRole,
    val campusZone: String,
    val isDemoMode: Boolean,
    val isAuthenticated: Boolean,
    val authorizationPolicyValid: Boolean = true
)

@Immutable
data class SafetyProtocolItem(
    val emergencyType: EmergencyType,
    val titleEn: String,
    val titleHi: String,
    val stepsEn: List<String>,
    val stepsHi: List<String>,
    val doNotEn: String,
    val doNotHi: String
)

@Immutable
data class EmergencyContact(
    val name: String,
    val department: String,
    val extensionOrNumber: String,
    val location: String
)

object SentraDefaults {
    const val CAMPUS_NAME = "IIST / IIP / IIMR Institutional Campus"
    const val ENTIRE_CAMPUS_ZONE = "Entire Campus"
    const val PROTOTYPE_MAX_SMS_RECIPIENTS = 5
    const val DEFAULT_DELIVERY_TARGET_SECONDS = 90
    const val DEFAULT_SMS_FALLBACK_TIMEOUT_SECONDS = 20

    val DEFAULT_CAMPUS_ZONES = listOf(
        "IIST Block A",
        "IIST Block B",
        "IIST Block C",
        "IIP",
        "IIMR",
        "Block A",
        "Block B",
        "Block C",
        "Hostel",
        "Library",
        "Auditorium",
        "Cafeteria",
        ENTIRE_CAMPUS_ZONE
    )

    val EMERGENCY_CONTACTS = listOf(
        EmergencyContact("Campus Security Control Room", "24x7 Security Desk", "Ext. 100 / Main Gate", "Security Office"),
        EmergencyContact("Campus Medical & First-Aid", "Health Center", "Ext. 108 / Ground Floor", "Central Medical Bay"),
        EmergencyContact("Fire Safety Officer", "Disaster Response", "Ext. 101", "Admin Block"),
        EmergencyContact("National Emergency Helpline (India)", "Police / Fire / Ambulance", "112", "External Emergency"),
        EmergencyContact("Hostel Warden Office", "Residential Safety", "Ext. 204", "Hostel Block")
    )

    val OFFLINE_SAFETY_PROTOCOLS = listOf(
        SafetyProtocolItem(
            emergencyType = EmergencyType.FIRE,
            titleEn = "Fire Emergency Protocol",
            titleHi = "अग्नि आपातकालीन प्रोटोकॉल",
            stepsEn = listOf(
                "Activate the nearest manual fire alarm call point if not already sounding.",
                "Evacuate immediately via the nearest marked fire staircase. Stay low if smoke is present.",
                "Proceed to your designated open-air Assembly Point and mark yourself Safe in SENTRA.",
                "Report missing persons or trapped individuals to Campus Security at the Assembly Point."
            ),
            stepsHi = listOf(
                "यदि अलार्म नहीं बज रहा है तो निकटतम मैनुअल फायर अलार्म चालू करें।",
                "निकटतम चिह्नित सीढ़ियों से तुरंत बाहर निकलें। धुआं होने पर नीचे झुककर चलें।",
                "निर्धारित खुले असेंबली पॉइंट पर जाएं और SENTRA में 'I AM SAFE' दबाएं।",
                "किसी व्यक्ति के फंसे होने की सूचना सुरक्षा अधिकारी को दें।"
            ),
            doNotEn = "NEVER use elevators or re-enter the building until ALL CLEAR is officially declared.",
            doNotHi = "लिफ्ट का उपयोग कभी न करें और आधिकारिक 'ALL CLEAR' से पहले भवन में वापस न जाएं।"
        ),
        SafetyProtocolItem(
            emergencyType = EmergencyType.EARTHQUAKE,
            titleEn = "Earthquake Safety Protocol",
            titleHi = "भूकंप सुरक्षा प्रोटोकॉल",
            stepsEn = listOf(
                "DROP onto hands and knees, COVER head and neck under a sturdy desk, HOLD ON until shaking stops.",
                "Stay clear of glass windows, heavy bookshelves, and overhead lighting.",
                "Once shaking completely stops, evacuate calmly via staircases to the open Assembly Point.",
                "Be prepared for aftershocks and await official inspection before returning indoors."
            ),
            stepsHi = listOf(
                "तुरंत झुकें (DROP), मजबूत मेज के नीचे सिर ढकें (COVER) और कंपन रुकने तक पकड़े रहें (HOLD ON)।",
                "कांच की खिड़कियों, भारी अलमारियों और बिजली के उपकरणों से दूर रहें।",
                "कंपन पूरी तरह रुकने के बाद शांत रहकर खुले असेंबली पॉइंट की ओर निकलें।",
                "आफ्टरशॉक के लिए सतर्क रहें और आधिकारिक अनुमति के बिना अंदर न जाएं।"
            ),
            doNotEn = "Do NOT run outside during active shaking or stand near exterior glass facades.",
            doNotHi = "भूकंप के कंपन के दौरान बाहर न दौड़ें और बाहरी दीवारों या कांच के पास खड़े न हों।"
        ),
        SafetyProtocolItem(
            emergencyType = EmergencyType.MEDICAL,
            titleEn = "Medical Emergency Protocol",
            titleHi = "चिकित्सा आपातकालीन प्रोटोकॉल",
            stepsEn = listOf(
                "Keep the affected corridor clear so medical responders and stretchers can pass unobstructed.",
                "Contact Campus First-Aid (Ext. 108) or call 112 immediately with exact building and room number.",
                "Do not move an injured person unless there is an immediate life-threatening hazard (fire/collapse).",
                "Stay with the patient and follow trained first-aid responder instructions."
            ),
            stepsHi = listOf(
                "चिकित्सा टीम के आवागमन के लिए गलियारा खाली रखें।",
                "भवन और कमरे के सही विवरण के साथ कैंपस फर्स्ट-एड (Ext. 108) या 112 पर तुरंत कॉल करें।",
                "जब तक तत्काल खतरा न हो, घायल व्यक्ति को हिलाएं नहीं।",
                "प्रशिक्षित चिकित्सा कर्मी के आने तक शांत रहें और निर्देशों का पालन करें।"
            ),
            doNotEn = "Do NOT crowd around the patient or administer unprescribed medication.",
            doNotHi = "रोगी के चारों ओर भीड़ न लगाएं और बिना चिकित्सकीय सलाह के कोई दवा न दें।"
        ),
        SafetyProtocolItem(
            emergencyType = EmergencyType.SECURITY,
            titleEn = "Security Threat / Lockdown Protocol",
            titleHi = "सुरक्षा खतरा / लॉकडाउन प्रोटोकॉल",
            stepsEn = listOf(
                "If inside a classroom or office: lock and barricade doors, turn off lights, silence phones.",
                "Move out of sight from hallway windows and remain completely quiet.",
                "If outdoors and a safe exit route exists, move rapidly away from the affected zone.",
                "Only open doors for verified uniformed security or law enforcement officers."
            ),
            stepsHi = listOf(
                "यदि कक्षा या कार्यालय में हैं: दरवाजे बंद और सुरक्षित करें, लाइट बंद करें और फोन साइलेंट रखें।",
                "खिड़कियों की नजर से दूर रहें और पूर्ण शांति बनाए रखें।",
                "यदि बाहर हैं और सुरक्षित मार्ग उपलब्ध है, तो प्रभावित क्षेत्र से तुरंत दूर जाएं।",
                "केवल सत्यापित सुरक्षा अधिकारियों के कहने पर ही दरवाजा खोलें।"
            ),
            doNotEn = "Do NOT trigger fire alarms unnecessarily or share unverified rumors.",
            doNotHi = "अनावश्यक रूप से फायर अलार्म न बजाएं और अपुष्ट अफवाहें न फैलाएं।"
        ),
        SafetyProtocolItem(
            emergencyType = EmergencyType.GAS_LEAK,
            titleEn = "Gas Leakage Protocol",
            titleHi = "गैस रिसाव प्रोटोकॉल",
            stepsEn = listOf(
                "Evacuate the affected laboratory or block immediately moving upwind to fresh air.",
                "Do not touch electrical switches, lighters, or spark-producing equipment.",
                "Alert the Campus Safety Officer once safely outside the hazard perimeter.",
                "Assemble at the designated Assembly Point and await technical clearance."
            ),
            stepsHi = listOf(
                "प्रभावित प्रयोगशाला या ब्लॉक से तुरंत हवा के विपरीत दिशा में खुली हवा में बाहर निकलें।",
                "बिजली के स्विच, लाइटर या चिंगारी पैदा करने वाले उपकरणों को न छुएं।",
                "सुरक्षित दूरी पर पहुंचकर सुरक्षा अधिकारी को सूचित करें।",
                "निर्धारित असेंबली पॉइंट पर एकत्रित हों और आधिकारिक जांच की प्रतीक्षा करें।"
            ),
            doNotEn = "NEVER switch lights on/off or use open flames inside a suspected gas leak zone.",
            doNotHi = "संदिग्ध गैस रिसाव क्षेत्र में कभी भी बिजली के स्विच ऑन/ऑफ न करें।"
        ),
        SafetyProtocolItem(
            emergencyType = EmergencyType.ELECTRICAL,
            titleEn = "Electrical Hazard Protocol",
            titleHi = "विद्युत खतरा प्रोटोकॉल",
            stepsEn = listOf(
                "Maintain a safe distance of at least 10 meters from exposed cables, sparking panels, or flooded floors.",
                "Do not touch any person in direct contact with a live electrical source.",
                "Notify Campus Electrical Maintenance and Security immediately to isolate the main breaker.",
                "Evacuate the affected wing via dry, unobstructed corridors."
            ),
            stepsHi = listOf(
                "खुले तारों, स्पार्किंग पैनल या गीले फर्श से कम से कम 10 मीटर की सुरक्षित दूरी बनाए रखें।",
                "करंट के संपर्क में आए व्यक्ति को सीधे हाथ से न छुएं।",
                "मुख्य पावर बंद करने के लिए तुरंत मेंटेनेंस और सुरक्षा टीम को सूचित करें।",
                "सूखे और सुरक्षित मार्ग से प्रभावित हिस्से को खाली करें।"
            ),
            doNotEn = "NEVER use water on an electrical fire or touch energized equipment.",
            doNotHi = "विद्युत आग पर कभी पानी न डालें और न ही बिजली के उपकरण को छुएं।"
        ),
        SafetyProtocolItem(
            emergencyType = EmergencyType.EVACUATION,
            titleEn = "General Campus Evacuation Protocol",
            titleHi = "सामान्य कैंपस निकासी प्रोटोकॉल",
            stepsEn = listOf(
                "Stop ongoing classes or lab work immediately and leave bulky belongings behind.",
                "Follow faculty wardens and directional exit signs calmly without running.",
                "Assist students or colleagues requiring mobility support.",
                "Gather at the designated Assembly Point and tap 'I AM SAFE' in SENTRA."
            ),
            stepsHi = listOf(
                "कक्षा या प्रयोगशाला का कार्य तुरंत रोकें और भारी सामान वहीं छोड़ दें।",
                "फैकल्टी और निकासी संकेतों का पालन करते हुए बिना भागे बाहर निकलें।",
                "जिन सहपाठियों को सहायता की आवश्यकता हो, उनकी मदद करें।",
                "असेंबली पॉइंट पर एकत्र हों और SENTRA में 'I AM SAFE' दर्ज करें।"
            ),
            doNotEn = "Do NOT block emergency vehicle access lanes or leave campus without checking in.",
            doNotHi = "आपातकालीन वाहनों के रास्ते अवरुद्ध न करें और बिना सूचना दिए परिसर न छोड़ें।"
        ),
        SafetyProtocolItem(
            emergencyType = EmergencyType.OTHER,
            titleEn = "General Emergency Advisory",
            titleHi = "सामान्य आपातकालीन सलाह",
            stepsEn = listOf(
                "Read the official alert instructions displayed by the Campus Administrator carefully.",
                "Follow instructions from faculty wardens and campus security personnel.",
                "Keep your mobile device charged and monitor SENTRA or SMS alerts for updates.",
                "Confirm your safety status using 'I AM SAFE' once you reach a secure area."
            ),
            stepsHi = listOf(
                "कैंपस प्रशासन द्वारा जारी आधिकारिक निर्देशों को ध्यान से पढ़ें।",
                "फैकल्टी और सुरक्षा कर्मियों के निर्देशों का पालन करें।",
                "अपना फोन चार्ज रखें और अगले अपडेट के लिए SENTRA या SMS देखते रहें।",
                "सुरक्षित स्थान पर पहुंचकर 'I AM SAFE' दबाएं।"
            ),
            doNotEn = "Do NOT ignore official institutional alerts or spread unverified information.",
            doNotHi = "आधिकारिक अलर्ट की अनदेखी न करें और अपुष्ट जानकारी न फैलाएं।"
        )
    )
}
