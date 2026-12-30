package app.ledgerline

/** Build-wide constants. Domain code lives in app.ledgerline.core / parse / sync. */
object Ledgerline {
    const val APP_ID: String = "app.ledgerline"
    /**
     * The watch app's applicationId is the SAME as the phone's: the Wearable Data Layer only connects
     * apps with the same package name and signing certificate (wear/CONTRACT.md). Only the watch
     * module's namespace (R class, Kotlin package) is [WEAR_NAMESPACE].
     */
    const val WEAR_APP_ID: String = APP_ID
    const val WEAR_NAMESPACE: String = "app.ledgerline.wear"

    /** Display time zone default (BUILD-SPEC: Asia/Kolkata). */
    const val DEFAULT_ZONE_ID: String = "Asia/Kolkata"
}
