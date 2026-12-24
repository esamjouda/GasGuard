/**
 * GasGuard - Upload Cooking Sessions to Firebase
 * 
 * SETUP:
 *   1. Download service account key from Firebase Console:
 *      - Go to Firebase Console → Project Settings (gear icon)
 *      - Click "Service accounts" tab
 *      - Click "Generate new private key"
 *      - Save as "serviceAccountKey.json" in this folder
 *   
 *   2. Run: node upload_sessions.js YOUR_DEVICE_ID
 *   
 * EXAMPLE:
 *   node upload_sessions.js GasGuard_XXXXXXXXXXXX
 */

const admin = require("firebase-admin");
const fs = require("fs");
const path = require("path");

// Settings come from scripts/.env (copy scripts/.env.example)
require("dotenv").config({ path: path.join(__dirname, ".env") });
const DATABASE_URL = process.env.FIREBASE_DATABASE_URL;
if (!DATABASE_URL) {
    console.error("\n❌ ERROR: FIREBASE_DATABASE_URL is not set in scripts/.env\n");
    process.exit(1);
}

// Look for service account key
const serviceAccountPath = path.join(__dirname, "serviceAccountKey.json");

if (!fs.existsSync(serviceAccountPath)) {
    console.error("\n❌ ERROR: serviceAccountKey.json not found!\n");
    console.error("To fix this:");
    console.error("  1. Go to Firebase Console → Project Settings (gear icon)");
    console.error("  2. Click 'Service accounts' tab");
    console.error("  3. Click 'Generate new private key'");
    console.error("  4. Save the file as 'serviceAccountKey.json' in this folder:");
    console.error(`     ${__dirname}\n`);
    process.exit(1);
}

// Initialize Firebase Admin with service account
const serviceAccount = require(serviceAccountPath);

if (!admin.apps.length) {
    admin.initializeApp({
        credential: admin.credential.cert(serviceAccount),
        databaseURL: DATABASE_URL
    });
}

const db = admin.database();

// Get device ID from command line
const DEVICE_ID = process.argv[2];

if (!DEVICE_ID) {
    console.error("\n❌ ERROR: Please provide your device ID!");
    console.error("\nUsage: node upload_sessions.js YOUR_DEVICE_ID");
    console.error("Example: node upload_sessions.js GasGuard_XXXXXXXXXXXX\n");
    process.exit(1);
}

async function main() {
    console.log("\n🍳 GasGuard Session Uploader");
    console.log("════════════════════════════════════════════\n");
    console.log(`📱 Device ID: ${DEVICE_ID}`);
    console.log(`🗄️  Database: ${DATABASE_URL}`);
    console.log(`📁 Path: /devices/${DEVICE_ID}/history/sessions\n`);

    // Read CSV file
    const csvPath = path.join(__dirname, "cooking_sessions.csv");
    
    if (!fs.existsSync(csvPath)) {
        console.error("❌ Error: cooking_sessions.csv not found!\n");
        process.exit(1);
    }

    const csvContent = fs.readFileSync(csvPath, "utf-8");
    const lines = csvContent.trim().split("\n");
    
    // Parse sessions (skip header)
    const sessions = [];
    for (let i = 1; i < lines.length; i++) {
        const values = lines[i].split(",");
        if (values.length >= 5) {
            sessions.push({
                startTime: parseInt(values[0]),
                endTime: parseInt(values[1]),
                durationSeconds: parseInt(values[2]),
                weightConsumed: parseFloat(values[3]),
                deviceId: DEVICE_ID
            });
        }
    }

    // Calculate stats
    const totalWeight = sessions.reduce((sum, s) => sum + s.weightConsumed, 0);
    const totalDuration = sessions.reduce((sum, s) => sum + s.durationSeconds, 0);
    const firstDate = new Date(sessions[0].startTime);
    const lastDate = new Date(sessions[sessions.length - 1].startTime);

    console.log("📊 Data Summary:");
    console.log(`   Sessions: ${sessions.length}`);
    console.log(`   Period: ${firstDate.toLocaleDateString()} - ${lastDate.toLocaleDateString()}`);
    console.log(`   Total gas: ${totalWeight.toFixed(2)} kg`);
    console.log(`   Total cooking time: ${(totalDuration / 3600).toFixed(1)} hours\n`);

    // Confirm
    const readline = require("readline");
    const rl = readline.createInterface({
        input: process.stdin,
        output: process.stdout
    });

    rl.question("⚠️  This will DELETE existing sessions. Continue? (yes/no): ", async (answer) => {
        if (answer.toLowerCase() !== "yes" && answer.toLowerCase() !== "y") {
            console.log("\n❌ Cancelled.\n");
            rl.close();
            process.exit(0);
        }

        try {
            const sessionsRef = db.ref(`/devices/${DEVICE_ID}/history/sessions`);
            
            // Delete existing
            console.log("\n🗑️  Deleting existing sessions...");
            await sessionsRef.remove();
            console.log("   ✅ Done");

            // Upload new sessions
            console.log("\n📤 Uploading new sessions...");
            const BATCH_SIZE = 50;
            let uploaded = 0;

            for (let i = 0; i < sessions.length; i += BATCH_SIZE) {
                const batch = sessions.slice(i, i + BATCH_SIZE);
                const updates = {};

                batch.forEach(session => {
                    const key = sessionsRef.push().key;
                    updates[key] = session;
                });

                await sessionsRef.update(updates);
                uploaded += batch.length;
                process.stdout.write(`\r   Progress: ${uploaded}/${sessions.length}`);
            }

            console.log("\n\n✅ Upload complete!");
            console.log(`\n🎉 ${sessions.length} sessions uploaded to device ${DEVICE_ID}\n`);

        } catch (error) {
            console.error("\n❌ Error:", error.message, "\n");
        }

        rl.close();
        process.exit(0);
    });
}

main();
