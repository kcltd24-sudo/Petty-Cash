# Implementation requirements

## Monthly Google Drive layout
Petty Cash/
  YYYY/
    Month/
      Petty_Cash_Month_YYYY.xlsx
      Receipts/
        TICKET_01.jpg
        TICKET_02.jpg

## Transaction fields (source workbook)
Date; Receipt no.; Description; Specifications; Amount deposited; Amount withdrawn; Charged to; Account; Received by; Approved by.

## Ticket rules
Payment/withdrawal tickets use YY + month code + 3-digit monthly sequence (example 26DE001). Sequence resets each month. Cash receiving records use N/A.

## Excel
Create one workbook per month, never one workbook with monthly tabs. The workbook should include the source columns, receipt hyperlinks, running balance, monthly deposited total, monthly withdrawn total and closing balance. Preserve the original receipt URLs during historical import.

## Receipts
Allow camera/gallery, multiple attachments, upload to the matching month's Receipts folder, and retain Drive file IDs and URLs. Preview only when the user's Drive permissions and file type permit. Do not automatically delete cloud files when ledger rows are edited or deleted.

## Reliability
Use an offline upload queue and retry when connectivity returns. Prevent duplicate uploads by storing upload state and Drive file IDs. Handle token expiry and revoked permissions gracefully.

## OAuth setup still required
Configure an Android OAuth client in Google Cloud Console, enable Google Drive API, add the package name and signing SHA-1, and implement the Google Sign-In / Drive authorization flow. Never embed a service-account private key in the APK.
