# RakshaAI — Offline Android SMS Anti-Fraud Assistant

Bharat AI-SoC Challenge 2026–27 | Problem Statement 3

## Overview
RakshaAI is an Android application that analyzes SMS messages locally to identify spam, phishing, credential theft, suspicious links, and social-engineering attempts.

## Features
- Offline SMS spam classification using TF-IDF and Logistic Regression
- Rule-based phishing and fraud-signal detection
- Hindi/Hinglish OTP request detection
- Detection of obfuscated text such as "0TP" and "Sh4re"
- URL and urgency analysis
- Risk classification with actionable safety recommendations
- Human-readable "Why this matters" explanations
- Experimental offline Llama 3.2 1B integration using ExecuTorch

## Architecture
SMS Input -> TF-IDF Classifier -> Security Signal Detectors -> Risk Assessment -> Explanation and Recommendations

The optional Llama model is separate from risk classification. AI-generated rewording is disabled in the current main interface pending further reliability validation.

## Technology
- Kotlin and Android SDK
- Python and scikit-learn for model training
- TF-IDF and Logistic Regression
- ExecuTorch with Llama 3.2 1B Instruct
- Local JSON model weights

## Results
- Original held-out SMS classifier accuracy: 98.21% on the UCI SMS dataset
- Detector development regression suite: 83 cases passed
- Mean steady-state SMS analysis latency: approximately 4.06 ms across 12 repeated OTP-scam scans
- Hardware tested: Samsung Galaxy M53 5G, 6 GB RAM
- Offline Llama model loading and device inference tests passed

Development regression results should not be interpreted as independent real-world phishing detection accuracy.

## Build Instructions
1. Clone this repository.
2. Open the project in Android Studio.
3. Sync the Gradle project.
4. Build and install the debug application.
5. Enter an SMS message and select Scan Message.

The included SMS classifier and deterministic detectors operate without an external API or Llama model.

## Llama Integration
The application includes experimental ExecuTorch integration for an optional local Llama 3.2 1B model. Model weights are not distributed in this repository. Use appropriately licensed model files and a compatible tokenizer for separate experimentation.

## Privacy
SMS analysis is designed to run locally on the device. Users can paste messages for analysis without sending their content to a cloud classification API.

## Limitations
Results may vary for unfamiliar languages, novel scam patterns, and adversarial messages. Users should independently verify suspicious requests through official channels.
