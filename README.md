# Petty Cash Manager — DEMO

This is an offline Android demo. It stores transactions locally on the phone and can export a monthly Excel (.xlsx) workbook using Android's Save As picker.

## Demo features
- Add, edit and delete petty-cash transactions
- Date selection and monthly ticket numbering (`YY` + month code + 3-digit sequence)
- Cash receiving rows use `N/A`
- Description, specifications, charged-to, account, received-by and approved-by fields
- Suggestions from previously saved values
- Deposited, withdrawn and running balance summary
- Export a selected month's transactions to a separate `.xlsx` workbook

## Not yet connected
- Google Sign-In and Google Drive folder creation
- Uploading receipt photos to Drive
- Automatic background monthly workbook creation/sync
- Import of the existing spreadsheet and its 90 receipt links
- Offline upload queue

Excel export is initiated manually in this demo. The final app will automate monthly folders and cloud sync after the Google Drive integration is implemented.

## Build APK with GitHub Actions
1. Upload the complete project folder contents to a GitHub repository.
2. Open the Actions tab and run **Build Android APK**, or push a commit.
3. Download the `PettyCash-debug-apk` artifact from the completed workflow.

## Local build
Requires JDK 17 and Gradle 8.9:
```bash
gradle assembleDebug
```


## Stage 1 — Receipt attachments
- Attach multiple images from the gallery to a transaction.
- Capture a full-size receipt photo using the device camera.
- Tap an attached receipt name to open it.
- Receipt images are copied into the app's private storage and remain on the device.
- Deleting a transaction does not automatically delete its receipt image files.
- This stage is local-only; Google Drive sync is not included yet.

Build using the existing GitHub Actions workflow. Test on a spare transaction first and keep a backup of the current repository before replacing files.
