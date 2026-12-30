package app.ledgerline.parse.email

// Email alert templates (rules as JSON data). Fixtures are synthetic. Sender patterns match the
// From header; real sender addresses and wording must be checked against the owner's inbox.

internal const val EMAIL_SBI_ALERT = """
{
  "id": "email.sbi.alert", "app": "sbi", "version": 1, "channel": "EMAIL", "confidence": 0.9,
  "senders": ["sbi\\.co\\.in"], "subjects": ["alert|transaction|debit|credit"],
  "patterns": [
    "A/C\\s*(?<account>[Xx*]+[0-9]{4})\\s+has\\s+a\\s+(?<dir>debit|credit)\\s+by\\s+(?:transfer\\s+|UPI\\s+|NEFT\\s+|IMPS\\s+|POS\\s+)?of\\s+(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+on\\s+(?<time>[0-9]{1,2}[/\\-][0-9]{1,2}[/\\-][0-9]{2,4})(?:\\s+by\\s+(?<payee>[^.]+?))?\\.?\\s+Info:?\\s*(?<desc>.+?)(?=\\.\\s|\\.?\\s+Avl|\\.?$)",
    "A/C\\s*(?<account>[Xx*]+[0-9]{4})\\s+has\\s+a\\s+(?<dir>debit|credit)\\s+by\\s+(?:transfer\\s+|UPI\\s+|NEFT\\s+|IMPS\\s+|POS\\s+)?of\\s+(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+on\\s+(?<time>[0-9]{1,2}[/\\-][0-9]{1,2}[/\\-][0-9]{2,4})(?:\\s+by\\s+(?<payee>[^.]+?))?(?=\\.|\\s+Avl|$)"
  ],
  "fixtures": [
    {"name": "upi_debit", "input": {"sender": "SBI Alerts <alerts@sbi.co.in>", "subject": "Transaction alert for your SBI account",
       "body": "Dear Customer,\nYour A/C XXXXX1234 has a debit by transfer of Rs 4,500.00 on 28/12/26. Info: UPI/DR/412345678905/ASHA VERMA/SBIN/asha.verma@oksbi. Avl Bal Rs 10,000.00\nRegards, SBI"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 450000, "payee": "ASHA VERMA", "vpa": "asha.verma@oksbi", "utr": "412345678905", "account": "SBI XX1234", "occurredAt": "SEEN"}},
    {"name": "neft_credit", "input": {"sender": "alerts@sbi.co.in", "subject": "Credit alert",
       "body": "Dear Customer, Your A/C XXXXX1234 has a credit by transfer of Rs 45,000.00 on 27/12/26 by ACME TECH PVT LTD. Avl Bal Rs 52,345.10"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 4500000, "payee": "ACME TECH PVT LTD", "account": "SBI XX1234", "occurredAt": "2026-12-27T12:00"}},
    {"name": "newsletter_not_txn", "input": {"sender": "alerts@sbi.co.in", "subject": "Transaction safety tips",
       "body": "Dear Customer, never share your OTP, PIN or CVV. SBI never asks for them. Stay safe this festive season."},
     "expect": {"outcome": "NO_MATCH"}}
  ]
}
"""

internal const val EMAIL_SLICE = """
{
  "id": "email.slice", "app": "slice", "version": 2, "channel": "EMAIL", "confidence": 0.9,
  "senders": ["slice"], "accountDefault": "Slice", "creditWords": "received",
  "patterns": [
    "You\\s+(?<dir>paid|received)\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?:to|from)\\s+(?<payee>[^(]+?)\\s*(?:\\((?<vpa>[^)]+)\\))?\\s+(?:using|via|on|in)\\s+(?:your\\s+)?slice[^.]*?(?:\\s+on\\s+(?<time>[0-9]{1,2}\\s+[A-Za-z]{3}\\s+[0-9]{4},?\\s+[0-9]{1,2}:[0-9]{2}\\s*[AaPp][Mm]))?\\.(?:.*?UPI\\s+Ref(?:erence)?\\s*No\\.?:?\\s*(?<utr>[0-9]{12}))?",
    "(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?<dir>debited)\\s+from\\s+your\\s+slice.{0,80}?Transaction\\s+date\\s+(?<time>[0-9]{1,2}-[A-Za-z]{3}-[0-9]{2,4})\\s+To\\s+(?<payee>.{1,80}?)\\s+RRN\\s+(?<utr>[0-9]{12})",
    "(?<dir>received)\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+via\\s+UPI\\s+in\\s+your\\s+slice.{0,120}?Transaction\\s+date\\s+(?<time>[0-9]{1,2}-[A-Za-z]{3}-[0-9]{2,4})\\s+From\\s+(?<payee>.{1,80}?)\\s+RRN\\s+(?<utr>[0-9]{12})"
  ],
  "fixtures": [
    {"name": "bank_debit", "input": {"sender": "slice <noreply@slice.bank.example>", "subject": "Your UPI debit transactions on 28-December-2026",
       "body": "Hi ASHA,\n₹250 debited from your slice account xx1234 via UPI.\nTransaction date\n28-Dec-26\nTo\nChai Wala\nRRN\n412345678901\nBest,\nTeam slice"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 25000, "payee": "Chai Wala", "utr": "412345678901", "occurredAt": "SEEN"}},
    {"name": "bank_credit", "input": {"sender": "slice <noreply@slice.bank.example>", "subject": "Your UPI credit transactions on 27-December-2026",
       "body": "Hi ASHA,\nYou have received ₹1,500 via UPI in your slice bank account xx1234. Avl. Bal. ₹2,300.48\nTransaction date\n27-Dec-26\nFrom\nRavi Kumar\nRRN\n412345678902\nBest,\nTeam slice"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 150000, "payee": "Ravi Kumar", "utr": "412345678902"}},
    {"name": "paid", "input": {"sender": "slice <no-reply@sliceit.example>", "subject": "Payment successful",
       "body": "Hi Asha, You paid ₹250 to Chai Wala (chai.wala@okaxis) using slice UPI on 28 Dec 2026, 10:42 AM. UPI Ref No: 412345678901. Team slice"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 25000, "payee": "Chai Wala", "vpa": "chai.wala@okaxis", "utr": "412345678901", "account": "Slice", "occurredAt": "2026-12-28T10:42"}},
    {"name": "received", "input": {"sender": "slice <no-reply@sliceit.example>", "subject": "Money received",
       "body": "You received ₹1,500 from Ravi Kumar in your slice account on 27 Dec 2026, 08:15 PM."},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 150000, "payee": "Ravi Kumar", "occurredAt": "2026-12-27T20:15"}},
    {"name": "marketing", "input": {"sender": "slice <hello@sliceit.example>", "subject": "Your weekend offer",
       "body": "Get up to ₹200 cashback when you pay with slice UPI this weekend. Limited period offer."},
     "expect": {"outcome": "NO_MATCH", "reason": "PROMO"}}
  ]
}
"""

internal const val EMAIL_SBI_CARD = """
{
  "id": "email.sbicard.receipt", "app": "sbi_card", "version": 1, "channel": "EMAIL", "confidence": 0.9,
  "senders": ["sbicard"], "subjects": ["transaction|alert|spent"],
  "patterns": [
    "(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+has\\s+been\\s+spent\\s+on\\s+your\\s+SBI\\s+Credit\\s+(?<account>Card\\s+ending\\s+[0-9]{4})\\s+at\\s+(?<payee>.+?)\\s+on\\s+(?<time>[0-9]{1,2}[/\\-][0-9]{1,2}[/\\-][0-9]{2,4}(?:\\s+[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)?)"
  ],
  "fixtures": [
    {"name": "card_receipt", "input": {"sender": "SBI Card <alerts@sbicard.example>", "subject": "Transaction Alert on your SBI Card",
       "body": "Dear Cardholder, Rs. 1,299.00 has been spent on your SBI Credit Card ending 4321 at MEGA MART on 28-12-2026 10:15:00. If not done by you, block your card in the app."},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 129900, "payee": "MEGA MART", "account": "SBI Card XX4321", "occurredAt": "2026-12-28T10:15"}},
    {"name": "statement_due", "input": {"sender": "SBI Card <statements@sbicard.example>", "subject": "Your SBI Card transaction statement",
       "body": "Your statement is ready. Total amount due Rs 8,450.00. Payment due date 05-01-2027."},
     "expect": {"outcome": "NO_MATCH", "reason": "UPCOMING"}}
  ]
}
"""

internal const val EMAIL_UPI_RECEIPT = """
{
  "id": "email.upi_app.receipt", "app": "upi_app", "version": 1, "channel": "EMAIL", "confidence": 0.85,
  "senders": ["phonepe|paytm"], "subjects": ["payment|transaction|receipt|paid|received"], "creditWords": "received",
  "patterns": [
    "(?:Payment|Transaction)\\s+Successful\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?<dir>Paid\\s+to|Received\\s+from)\\s+(?<payee>.+?)(?:\\s+(?<vpa>[A-Za-z0-9.\\-_]+@[A-Za-z][A-Za-z0-9]+))?\\s+(?:UTR|UPI\\s+Ref(?:\\s*No)?)\\.?:?\\s*(?<utr>[0-9]{12})(?:\\s+(?:Debited\\s+from|Credited\\s+to)\\s+(?<account>.*?[Xx*]{2,}[0-9]{4}))?",
    "(?:Payment|Transaction)\\s+(?:Failed|Declined)\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?:Paid\\s+to|To)\\s+(?<payee>.+?)(?=\\s+(?:Reason|Any|If)\\b|\\.(?:\\s|$)|$)"
  ],
  "fixtures": [
    {"name": "phonepe_receipt", "input": {"sender": "PhonePe <noreply@phonepe.example>", "subject": "Payment receipt",
       "body": "Payment Successful\n₹2,000\nPaid to Ravi Kumar\nravi.kumar@ybl\nUTR 412345678903\nDebited from State Bank of India XXXXXX1234\n28 Dec 2026, 10:40 AM"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 200000, "payee": "Ravi Kumar", "vpa": "ravi.kumar@ybl", "utr": "412345678903", "account": "SBI XX1234", "occurredAt": "2026-12-28T10:40"}},
    {"name": "paytm_received", "input": {"sender": "Paytm <no-reply@paytm.example>", "subject": "Money received",
       "body": "Transaction Successful ₹500 Received from Neha Gupta UPI Ref No: 412345678912 Credited to SBI A/c XX1234 27 Dec 2026, 09:05 PM"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 50000, "payee": "Neha Gupta", "utr": "412345678912", "account": "SBI XX1234"}},
    {"name": "failed", "input": {"sender": "PhonePe <noreply@phonepe.example>", "subject": "Payment failed",
       "body": "Payment Failed ₹750 Paid to Mega Mart Reason: bank server busy. Any amount debited will be refunded."},
     "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 75000, "payee": "Mega Mart"}}
  ]
}
"""

internal const val EMAIL_STATEMENT = """
{
  "id": "email.statement.lines", "app": "sbi", "version": 1, "channel": "EMAIL", "confidence": 0.8, "multi": true,
  "senders": ["sbi"], "subjects": ["statement"], "creditWords": "cr",
  "patterns": [
    "^(?<time>[0-9]{1,2}[/\\-][0-9]{1,2}[/\\-][0-9]{2,4}|[0-9]{1,2}\\s+[A-Za-z]{3}\\s+[0-9]{2,4})\\s+(?<desc>.+?)\\s+(?<amount>[0-9][0-9,]*\\.[0-9]{2})\\s*(?<dir>Dr|Cr)\\b"
  ],
  "fixtures": [
    {"name": "three_lines", "count": 3, "input": {"sender": "SBI <estatement@sbi.co.in>", "subject": "Your account statement for December",
       "body": "Date Narration Amount\n26-12-26 UPI/DR/412345678901/CHAI WALA/YESB/chai.wala@okaxis 150.00 Dr\n26-12-26 NEFT-ACME TECH PVT LTD 45,000.00 Cr\n27-12-26 ATM WDL S1AB0123 2,000.00 Dr\nClosing balance 52,345.10"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 15000, "payee": "CHAI WALA", "vpa": "chai.wala@okaxis", "utr": "412345678901", "occurredAt": "2026-12-26T12:00"}},
    {"name": "statement_without_rows", "input": {"sender": "SBI <estatement@sbi.co.in>", "subject": "Your account statement is attached",
       "body": "Dear Customer, please find your statement attached. The PDF is protected."},
     "expect": {"outcome": "NO_MATCH"}}
  ]
}
"""

object BundledEmailTemplates {
    /** Order matters: the statement template must come before the generic SBI alert. */
    val all: List<String> = listOf(EMAIL_STATEMENT, EMAIL_SBI_ALERT, EMAIL_SLICE, EMAIL_SBI_CARD, EMAIL_UPI_RECEIPT)
}
