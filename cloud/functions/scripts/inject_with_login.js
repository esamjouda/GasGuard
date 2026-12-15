// inject_with_login.js
const { initializeApp } = require("firebase/app");
const { getDatabase, ref, update } = require("firebase/database");
const { getAuth, signInWithEmailAndPassword } = require("firebase/auth");
const path = require("path");

// Settings come from scripts/.env (copy scripts/.env.example)
require("dotenv").config({ path: path.join(__dirname, ".env") });
const REQUIRED = ["FIREBASE_WEB_API_KEY", "FIREBASE_PROJECT_ID", "FIREBASE_DATABASE_URL",
    "FIREBASE_AUTH_EMAIL", "FIREBASE_AUTH_PASSWORD", "DEVICE_ID"];
const missing = REQUIRED.filter((key) => !process.env[key]);
if (missing.length) {
    console.error(`Missing settings in scripts/.env: ${missing.join(", ")}`);
    process.exit(1);
}

const USER_EMAIL = process.env.FIREBASE_AUTH_EMAIL;
const USER_PASS = process.env.FIREBASE_AUTH_PASSWORD;
const DEVICE_ID = process.env.DEVICE_ID;

const DAYS_TO_GENERATE = 30;

// Firebase Config
const firebaseConfig = {
  apiKey: process.env.FIREBASE_WEB_API_KEY,
  authDomain: `${process.env.FIREBASE_PROJECT_ID}.firebaseapp.com`,
  databaseURL: process.env.FIREBASE_DATABASE_URL,
  projectId: process.env.FIREBASE_PROJECT_ID,
};

// Initialize
const app = initializeApp(firebaseConfig);
const auth = getAuth(app);
const db = getDatabase(app);

function generateRandom(min, max) {
    return Math.random() * (max - min) + min;
}

async function injectData() {
    try {
        console.log(`Logging in as ${USER_EMAIL}...`);
        await signInWithEmailAndPassword(auth, USER_EMAIL, USER_PASS);
        console.log("Logged in!");

        console.log(`Generating ${DAYS_TO_GENERATE} days of cooking data...`);
        
        const sessions = {};
        const now = new Date();
        let totalGasConsumed = 0;

        // Loop backwards from today
        for (let i = DAYS_TO_GENERATE; i >= 0; i--) {
            const currentDate = new Date(now);
            currentDate.setDate(now.getDate() - i);
            
            // --- LOGIC: 3 Students Cooking Habits ---
            
            // 1. BREAKFAST (Quick: Coffee, Eggs) - 70% chance
            if (Math.random() > 0.3) {
                const start = new Date(currentDate);
                start.setHours(generateRandom(7, 9), generateRandom(0, 59));
                
                const durationMins = generateRandom(5, 12); 
                const consumed = generateRandom(0.02, 0.05); 
                
                const end = new Date(start.getTime() + durationMins * 60000);
                
                sessions[start.getTime()] = {
                    start_time: start.getTime(),
                    end_time: end.getTime(),
                    duration_sec: Math.floor(durationMins * 60),
                    weight_consumed_kg: parseFloat(consumed.toFixed(3))
                };
                totalGasConsumed += consumed;
            }

            // 2. DINNER (Heavy: Pasta, Rice, Chicken) - 90% chance
            if (Math.random() > 0.1) {
                const start = new Date(currentDate);
                start.setHours(generateRandom(18, 21), generateRandom(0, 59)); 
                
                const isHeavyMeal = Math.random() > 0.4;
                const durationMins = isHeavyMeal ? generateRandom(30, 60) : generateRandom(15, 30);
                const consumed = isHeavyMeal ? generateRandom(0.15, 0.35) : generateRandom(0.08, 0.15);
                
                const end = new Date(start.getTime() + durationMins * 60000);
                
                sessions[start.getTime()] = {
                    start_time: start.getTime(),
                    end_time: end.getTime(),
                    duration_sec: Math.floor(durationMins * 60),
                    weight_consumed_kg: parseFloat(consumed.toFixed(3))
                };
                totalGasConsumed += consumed;
            }

            // 3. WEEKEND LUNCH
            if (currentDate.getDay() === 0 || currentDate.getDay() === 6) {
                if (Math.random() > 0.5) { 
                    const start = new Date(currentDate);
                    start.setHours(generateRandom(12, 14), generateRandom(0, 59));
                    
                    const durationMins = generateRandom(20, 40);
                    const consumed = generateRandom(0.1, 0.2);
                    
                    const end = new Date(start.getTime() + durationMins * 60000);
                    
                    sessions[start.getTime()] = {
                        start_time: start.getTime(),
                        end_time: end.getTime(),
                        duration_sec: Math.floor(durationMins * 60),
                        weight_consumed_kg: parseFloat(consumed.toFixed(3))
                    };
                    totalGasConsumed += consumed;
                }
            }
        }

        console.log(`Generated ${Object.keys(sessions).length} sessions.`);
        console.log(`Total Simulated Gas Usage: ${totalGasConsumed.toFixed(2)} kg`);

        // Upload to Firebase
        const historyRef = ref(db, `devices/${DEVICE_ID}/history/sessions`);
        
        // Update data
        await update(historyRef, sessions);
        
        console.log("✅ Data Injection Complete! Check your App.");
        process.exit();

    } catch (error) {
        console.error("❌ Error:", error.message);
        process.exit(1);
    }
}

injectData();