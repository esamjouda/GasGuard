/**
 * GasGuard Cloud Functions
 *
 * Configuration comes from functions/.env (see .env.example).
 *
 * FUNCTIONS:
 * 1. gasLeakAlert - Detects leak, sends FCM, waits 60s, sends email if not acknowledged
 * 2. acknowledgeAlert - Logs acknowledgment to history
 * 3. onDeviceCreated - Sets created_at timestamp for new devices
 * 4. healthCheck - HTTP endpoint to verify functions are running
 */

require('dotenv').config();

const functions = require("firebase-functions/v1");
const admin = require("firebase-admin");
const nodemailer = require("nodemailer");

// Realtime Database instance name (the part before .firebaseio.com), set in .env
const DB_INSTANCE = process.env.DATABASE_INSTANCE;
const DATABASE_URL = `https://${DB_INSTANCE}.firebaseio.com`;

admin.initializeApp({
    databaseURL: DATABASE_URL
});

// --- 1. CONFIGURATION ---
const gmailEmail = process.env.GMAIL_EMAIL || "";
const gmailPassword = process.env.GMAIL_PASSWORD || "";

functions.logger.info("GasGuard Functions Starting", { 
    emailConfigured: !!gmailEmail, 
    passwordConfigured: !!gmailPassword 
});

let transporter = null;
if (gmailEmail && gmailPassword) {
    transporter = nodemailer.createTransport({
        service: "gmail",
        auth: {
            user: gmailEmail,
            pass: gmailPassword
        }
    });
    functions.logger.info("Email transporter configured successfully");
} else {
    functions.logger.warn("Email transporter NOT configured - check .env file");
}

function generateAlertId() {
    return `alert_${Date.now()}_${Math.random().toString(36).substr(2, 9)}`;
}

// --- 2. MAIN ALERT LOGIC ---
exports.gasLeakAlert = functions
    .runWith({ timeoutSeconds: 300, memory: '256MB' })
    .database.instance(DB_INSTANCE)
    .ref("/devices/{deviceId}/status")
    .onUpdate(async (change, context) => {
        const previousStatus = change.before.val();
        const currentStatus = change.after.val();
        const deviceId = context.params.deviceId;
        const deviceRoot = `/devices/${deviceId}`;

        functions.logger.info(`Status Change for ${deviceId}: ${previousStatus} -> ${currentStatus}`);

        // =========================================================
        // SCENARIO A: Status Changed to LEAK
        // =========================================================
        if (currentStatus === "LEAK" && previousStatus !== "LEAK") {
            functions.logger.warn(`🚨 NEW LEAK DETECTED on ${deviceId}`);

            // 1. FETCH CURRENT DATA
            let deviceData = null;
            try {
                const deviceSnap = await admin.database().ref(deviceRoot).once("value");
                deviceData = deviceSnap.val();
                functions.logger.info("Device data fetched", { 
                    gas_ppm: deviceData?.gas_ppm,
                    has_fcm_token: !!deviceData?.config?.fcm_token,
                    has_email: !!deviceData?.config?.email
                });
            } catch (e) {
                functions.logger.error("Failed to fetch device data", e);
            }

            // Check for duplicate alert. Only a recent one counts: an old alert that was never closed
            // (SAFE lost, or handled before the alert was stored) must not silence a new leak.
            const alertAge = Date.now() - ((deviceData && deviceData.alert_start_time) || 0);
            if (deviceData && deviceData.active_alert_id && alertAge < 120000) {
                functions.logger.info(`Alert ${deviceData.active_alert_id} already active. Skipping duplicate.`);
                return null;
            }

            const alertId = generateAlertId();
            const now = Date.now();
            const currentPpm = (deviceData && deviceData.gas_ppm) ? deviceData.gas_ppm : 0;

            functions.logger.info(`Alert ID: ${alertId}, Gas PPM: ${currentPpm}`);

            // 2. SET ALERT STATE
            try {
                await admin.database().ref(deviceRoot).update({
                    'acknowledged': false,
                    'active_alert_id': alertId,
                    'alert_start_time': now,
                    'email_sent': false
                });
                
                // Log to history
                await admin.database().ref(`${deviceRoot}/history/alerts`).push({
                    timestamp: now,
                    type: "LEAK",
                    value: currentPpm,
                    alert_id: alertId,
                    resolved: false
                });
                functions.logger.info("Alert state saved and logged to history");
            } catch (e) {
                functions.logger.error("Failed to set alert state", e);
                return null;
            }

            // 3. SEND FCM NOTIFICATION (HYBRID: notification + data)
            const fcmToken = deviceData?.config?.fcm_token;
            
            if (fcmToken) {
                functions.logger.info("Sending FCM notification...", { tokenPrefix: fcmToken.substring(0, 20) });
                
                const message = {
                    // NOTIFICATION BLOCK - Required for background delivery!
                    notification: {
                        title: "🚨 GAS LEAK DETECTED!",
                        body: `Critical gas level (${currentPpm} PPM) detected! Tap to acknowledge.`
                    },
                    // DATA BLOCK - Extra info for the app
                    data: {
                        click_action: "OPEN_MAIN_ACTIVITY",
                        status: "LEAK",
                        deviceId: deviceId,
                        alertId: alertId,
                        isCritical: "true",
                        gasPpm: String(currentPpm),
                        timestamp: String(now),
                        sound: "alarm"
                    },
                    // ANDROID-SPECIFIC CONFIG
                    android: {
                        priority: "high",
                        ttl: 3600000,
                        notification: {
                            channelId: "gas_leak_critical_alerts",
                            priority: "max",
                            defaultSound: true,
                            defaultVibrateTimings: true,
                            visibility: "public",
                            notificationCount: 1
                        }
                    },
                    // iOS support (if needed in future)
                    apns: {
                        headers: {
                            "apns-priority": "10",
                            "apns-push-type": "alert"
                        },
                        payload: {
                            aps: {
                                alert: {
                                    title: "🚨 GAS LEAK DETECTED!",
                                    body: `Critical gas level (${currentPpm} PPM) detected! Tap to acknowledge.`
                                },
                                sound: "default",
                                badge: 1,
                                "content-available": 1
                            }
                        }
                    },
                    token: fcmToken
                };

                try {
                    const response = await admin.messaging().send(message);
                    functions.logger.info("✅ FCM message sent successfully!", { messageId: response });
                } catch (fcmError) {
                    functions.logger.error("❌ FCM send failed", {
                        code: fcmError.code,
                        message: fcmError.message
                    });
                    
                    // Handle invalid tokens
                    if (fcmError.code === 'messaging/registration-token-not-registered' ||
                        fcmError.code === 'messaging/invalid-registration-token') {
                        functions.logger.warn("Removing invalid FCM token from database...");
                        await admin.database().ref(`${deviceRoot}/config/fcm_token`).remove();
                    }
                }
            } else {
                functions.logger.warn("⚠️ No FCM token configured - cannot send push notification");
            }

            // 4. WAIT 60 SECONDS FOR ACKNOWLEDGEMENT
            functions.logger.info("⏳ Waiting 60 seconds for user acknowledgement...");
            await new Promise(resolve => setTimeout(resolve, 60000));

            // 5. CHECK STATUS & SEND EMAIL IF NOT ACKNOWLEDGED
            try {
                const freshSnap = await admin.database().ref(deviceRoot).once("value");
                const freshData = freshSnap.val();

                const shouldSendEmail = (
                    freshData &&
                    freshData.status === "LEAK" &&
                    freshData.active_alert_id === alertId &&
                    freshData.acknowledged === false &&
                    freshData.email_sent !== true
                );

                functions.logger.info("Status check after 60s", { 
                    status: freshData?.status, 
                    acknowledged: freshData?.acknowledged,
                    emailAlreadySent: freshData?.email_sent,
                    shouldSendEmail 
                });

                if (shouldSendEmail) {
                    functions.logger.info("📧 User did NOT acknowledge! Sending emergency email...");

                    // Mark as sent first to prevent duplicates
                    await admin.database().ref(`${deviceRoot}/email_sent`).set(true);

                    const recipientEmail = freshData?.config?.email;

                    if (recipientEmail && transporter) {
                        const mailOptions = {
                            from: `GasGuard Alert <${gmailEmail}>`,
                            to: recipientEmail,
                            subject: "🚨 URGENT: Gas Leak Unattended - Immediate Action Required",
                            text: `
=============================================
        CRITICAL GAS LEAK ALERT
=============================================

Device: ${deviceId}
Time: ${new Date(now).toISOString()}
Gas Level: ${freshData.gas_ppm || 'Unknown'} PPM
Status: ACTIVE LEAK (NOT ACKNOWLEDGED)

Your gas monitoring system detected a leak 60 seconds ago.
The mobile app alert was NOT acknowledged.

IMMEDIATE ACTIONS REQUIRED:
1. Do NOT switch on/off any electrical appliances
2. Open all windows and doors immediately  
3. Turn off gas supply at the main valve
4. Evacuate all people from the premises
5. Call emergency services if gas smell persists

This is an automated safety message from GasGuard.
Alert ID: ${alertId}
                            `,
                            html: `
<div style="font-family: Arial, sans-serif; max-width: 600px; margin: 0 auto;">
    <div style="background-color: #D32F2F; color: white; padding: 20px; text-align: center;">
        <h1 style="margin: 0;">⚠️ CRITICAL GAS LEAK ALERT ⚠️</h1>
    </div>
    
    <div style="padding: 20px; background-color: #FFEBEE;">
        <table style="width: 100%; border-collapse: collapse;">
            <tr>
                <td style="padding: 10px; border-bottom: 1px solid #FFCDD2;"><strong>Device:</strong></td>
                <td style="padding: 10px; border-bottom: 1px solid #FFCDD2;">${deviceId}</td>
            </tr>
            <tr>
                <td style="padding: 10px; border-bottom: 1px solid #FFCDD2;"><strong>Time:</strong></td>
                <td style="padding: 10px; border-bottom: 1px solid #FFCDD2;">${new Date(now).toLocaleString()}</td>
            </tr>
            <tr>
                <td style="padding: 10px; border-bottom: 1px solid #FFCDD2;"><strong>Gas Level:</strong></td>
                <td style="padding: 10px; border-bottom: 1px solid #FFCDD2; color: #D32F2F; font-weight: bold;">${freshData.gas_ppm || 'Unknown'} PPM</td>
            </tr>
            <tr>
                <td style="padding: 10px;"><strong>Status:</strong></td>
                <td style="padding: 10px; color: #D32F2F; font-weight: bold;">ACTIVE LEAK (NOT ACKNOWLEDGED)</td>
            </tr>
        </table>
        
        <p style="margin-top: 20px; color: #B71C1C; font-weight: bold;">
            Your gas monitoring system detected a leak 60 seconds ago.<br>
            The mobile app alert was NOT acknowledged.
        </p>
        
        <div style="background-color: white; padding: 15px; border-radius: 8px; margin-top: 20px;">
            <h3 style="color: #D32F2F; margin-top: 0;">🆘 IMMEDIATE ACTIONS REQUIRED:</h3>
            <ol style="line-height: 1.8;">
                <li><strong>Do NOT</strong> switch on/off any electrical appliances</li>
                <li>Open all windows and doors <strong>immediately</strong></li>
                <li>Turn off gas supply at the main valve</li>
                <li>Evacuate all people from the premises</li>
                <li>Call emergency services if gas smell persists</li>
            </ol>
        </div>
        
        <p style="font-size: 12px; color: #666; margin-top: 20px; text-align: center;">
            Alert ID: ${alertId}<br>
            GasGuard Automated Safety System
        </p>
    </div>
</div>
                            `
                        };

                        try {
                            const info = await transporter.sendMail(mailOptions);
                            functions.logger.info("✅ Email sent successfully!", { messageId: info.messageId });
                        } catch (emailError) {
                            functions.logger.error("❌ Email send failed", emailError);
                        }
                    } else {
                        if (!recipientEmail) {
                            functions.logger.warn("No emergency email configured in device settings");
                        }
                        if (!transporter) {
                            functions.logger.warn("Email transporter not configured (check .env)");
                        }
                    }
                } else {
                    functions.logger.info("✅ Alert was acknowledged or status changed. Email not needed.");
                }
            } catch (checkError) {
                functions.logger.error("Final status check failed", checkError);
            }
        }

        // =========================================================
        // SCENARIO B: Status Changed to SAFE (Leak Resolved)
        // =========================================================
        else if (currentStatus === "SAFE" && previousStatus === "LEAK") {
            functions.logger.info(`✅ Leak resolved on ${deviceId}`);

            try {
                // Clear alert flags
                await admin.database().ref(deviceRoot).update({
                    'acknowledged': false,
                    'active_alert_id': null,
                    'alert_start_time': null,
                    'email_sent': null
                });

                // Mark history alerts as resolved
                const historyRef = admin.database().ref(`${deviceRoot}/history/alerts`);
                const activeSnap = await historyRef.orderByChild('resolved').equalTo(false).once('value');

                if (activeSnap.exists()) {
                    const updates = {};
                    activeSnap.forEach((child) => {
                        updates[`${child.key}/resolved`] = true;
                        updates[`${child.key}/resolved_time`] = Date.now();
                    });
                    await historyRef.update(updates);
                    functions.logger.info("Alert history marked as resolved");
                }
            } catch (e) {
                functions.logger.error("Failed to clear alert", e);
            }
        }

        return null;
    });

// --- 3. ACKNOWLEDGEMENT HANDLER ---
exports.acknowledgeAlert = functions
    .database.instance(DB_INSTANCE)
    .ref("/devices/{deviceId}/acknowledged")
    .onUpdate(async (change, context) => {
        const wasAck = change.before.val();
        const isAck = change.after.val();

        if (isAck === true && wasAck === false) {
            const deviceId = context.params.deviceId;
            functions.logger.info(`✅ Alert acknowledged by user on ${deviceId}`);

            try {
                // Log acknowledgment to history
                await admin.database().ref(`/devices/${deviceId}/history/alerts`).push({
                    timestamp: Date.now(),
                    type: "ACKNOWLEDGED",
                    value: 0,
                    resolved: true
                });
            } catch (e) {
                functions.logger.error("Failed to log acknowledgement", e);
            }
        }
        return null;
    });

// --- 4. NEW DEVICE HANDLER ---
exports.onDeviceCreated = functions
    .database.instance(DB_INSTANCE)
    .ref("/devices/{deviceId}")
    .onCreate(async (snapshot, context) => {
        const deviceId = context.params.deviceId;
        functions.logger.info(`📱 New device registered: ${deviceId}`);
        
        try {
            await admin.database().ref(`/devices/${deviceId}/created_at`).set(Date.now());
        } catch (e) {
            functions.logger.error("Error setting created_at", e);
        }
        
        return null;
    });

// --- 5. HEALTH CHECK ---
exports.healthCheck = functions.https.onRequest((req, res) => {
    res.json({
        status: "ok",
        timestamp: new Date().toISOString(),
        emailConfigured: !!transporter
    });
});
