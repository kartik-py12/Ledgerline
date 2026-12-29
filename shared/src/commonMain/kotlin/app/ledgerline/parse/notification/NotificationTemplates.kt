package app.ledgerline.parse.notification

// Notification templates (rules as JSON data, decoded at runtime). All texts in fixtures are
// synthetic: invented names, VPAs, UTRs and masked accounts. Real bank/app wording varies and
// must be checked against the owner's phone; a template that stops matching shows up as
// TextResult.Unparsed in the health monitor.
//
// Common sub-patterns (inlined in each regex):
//   amount  (?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)
//   money   (?:₹|Rs\\.?|INR)\\s*

internal const val SMS_SBI_UPI = """
{
  "id": "sms.sbi.upi", "app": "sbi", "version": 1, "channel": "NOTIFICATION", "confidence": 0.9,
  "packages": ["@sms"], "senders": ["SBI"],
  "patterns": [
    "A/C\\s*(?<account>[Xx*]+[0-9]{4})\\s+(?<dir>debited|credited)\\s+by\\s+(?:Rs\\.?\\s*)?(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+on\\s+(?:date\\s+)?(?<time>[0-9]{1,2}[A-Za-z]{3}[0-9]{2})\\s+(?:trf\\s+to|by)\\s+(?:(?<payee>[^()]+?)\\s+)?\\(?Ref\\s*no\\.?\\s*(?<utr>[0-9]{12})"
  ],
  "fixtures": [
    {"name": "upi_debit", "input": {"sender": "AD-SBIUPI", "body": "Dear UPI user A/C X1234 debited by 150.0 on date 28Dec26 trf to CHAI WALA Refno 412345678901. If not u? call your bank. -SBI"},
     "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "DEBIT", "amountPaise": 15000, "payee": "CHAI WALA", "utr": "412345678901", "account": "SBI XX1234", "occurredAt": "SEEN"}},
    {"name": "upi_credit_with_name", "input": {"sender": "VM-SBIUPI", "body": "Dear SBI UPI User, ur A/cX1234 credited by Rs500 on 27Dec26 by NEHA GUPTA (Ref no 412345678912)"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 50000, "payee": "NEHA GUPTA", "utr": "412345678912", "account": "SBI XX1234", "occurredAt": "2026-12-27T12:00"}},
    {"name": "upi_credit_no_name", "input": {"sender": "VM-SBIUPI", "body": "Dear SBI UPI User, ur A/cX1234 credited by Rs1,000.50 on 28Dec26 by (Ref no 412345678922)"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 100050, "utr": "412345678922"}},
    {"name": "otp_never_parsed", "input": {"sender": "AD-SBIOTP", "body": "482913 is your OTP for UPI txn of Rs 150 to CHAI WALA. Do not share it with anyone. -SBI"},
     "expect": {"outcome": "NO_MATCH", "reason": "OTP"}},
    {"name": "collect_request", "input": {"sender": "AD-SBIUPI", "body": "MEGA MART has requested Rs 999.00 from your A/C X1234 via UPI. Approve only if you know them. -SBI"},
     "expect": {"outcome": "NO_MATCH", "reason": "REQUEST"}}
  ]
}
"""

// A failed UPI payment's money coming back. Direction DEBIT with status REVERSED: it is about the
// original debit, joins it by the UTR (or within the matcher's reversal window) and takes it out of
// totals. A merchant refund ("refunded ... by AMAZON") is a separate credit and is not matched here.
internal const val SMS_UPI_REVERSAL = """
{
  "id": "sms.upi.reversal", "app": "bank", "version": 1, "channel": "NOTIFICATION", "confidence": 0.85,
  "packages": ["@sms"], "direction": "DEBIT", "status": "REVERSED",
  "patterns": [
    "(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?:has\\s+been\\s+|is\\s+)?(?:reversed|credited\\s+back)\\s+(?:to|in|into)\\s+(?:your\\s+)?A/?c\\s*(?<account>[Xx*]+[0-9]{4})(?:[^\\n]{0,100}?Ref\\.?\\s*(?:No\\.?)?\\s*:?\\s*(?<utr>[0-9]{12}))?",
    "(?:UPI\\s+)?(?:txn|transaction)\\s+(?:of\\s+)?(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)(?:[^\\n]{0,60}?Ref\\.?\\s*(?:No\\.?)?\\s*:?\\s*(?<utr>[0-9]{12}))?[^\\n]{0,60}?\\bhas\\s+been\\s+reversed\\b[^\\n]{0,40}?A/?c\\s*(?<account>[Xx*]+[0-9]{4})"
  ],
  "fixtures": [
    {"name": "reversal_with_ref", "input": {"sender": "AD-SBIUPI", "body": "Rs.250.00 reversed to your A/c XX1234 for failed UPI txn Ref No 412345678933 on 28Dec26. -SBI"},
     "expect": {"outcome": "MATCH", "status": "REVERSED", "direction": "DEBIT", "amountPaise": 25000, "utr": "412345678933", "account": "SBI XX1234"}},
    {"name": "reversal_txn_first", "input": {"sender": "VM-HDFCBK", "body": "UPI txn of Rs 99.00 Ref 412345678944 has been reversed to A/c XX5678. -HDFC Bank"},
     "expect": {"outcome": "MATCH", "status": "REVERSED", "amountPaise": 9900, "utr": "412345678944"}},
    {"name": "merchant_refund_is_not_a_reversal", "input": {"sender": "AD-SBIINB", "body": "Rs 499.00 refunded to your A/c XX1234 by AMAZON on 28Dec26."},
     "expect": {"outcome": "NO_MATCH"}}
  ]
}
"""

internal const val SMS_BANK_TRANSFER_CREDIT = """
{
  "id": "sms.bank.transfer_credit", "app": "bank", "version": 1, "channel": "NOTIFICATION", "confidence": 0.85,
  "packages": ["@sms"], "senders": ["SBI|HDFC|ICICI|AXIS|KOTAK"], "direction": "CREDIT",
  "patterns": [
    "A/C\\s*(?<account>[Xx*]+[0-9]{4})\\s+has\\s+(?:a\\s+)?credit\\s+for\\s+(?:NEFT|IMPS|RTGS|UPI)\\s+transaction\\s+of\\s+(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+on\\s+(?<time>[0-9]{1,2}[/\\-][0-9]{1,2}[/\\-][0-9]{2,4})\\s+by\\s+(?<payee>.+?)(?=\\.|\\s+Avl|\\s+-|$)"
  ],
  "fixtures": [
    {"name": "salary_neft", "input": {"sender": "JD-SBIINB", "body": "Your A/C XXXXX1234 has credit for NEFT transaction of Rs 45,000.00 on 28/12/26 by ACME TECH PVT LTD. Avl Bal Rs 52,345.10 -SBI"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 4500000, "payee": "ACME TECH PVT LTD", "account": "SBI XX1234", "occurredAt": "SEEN"}},
    {"name": "balance_only_not_txn", "input": {"sender": "JD-SBIINB", "body": "Avl Bal in your A/C XXXXX1234 is Rs 52,345.10 as on 28/12/26. -SBI"},
     "expect": {"outcome": "NO_MATCH"}}
  ]
}
"""

internal const val SMS_SBI_CARD = """
{
  "id": "sms.sbi.card", "app": "sbi_card", "version": 1, "channel": "NOTIFICATION", "confidence": 0.9,
  "packages": ["@sms"], "senders": ["SBICRD|SBICARD|SBI\\s*Card"],
  "patterns": [
    "(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+spent\\s+on\\s+your\\s+SBI\\s+Credit\\s+(?<account>Card\\s+ending\\s+[0-9]{4})\\s+at\\s+(?<payee>.+?)\\s+on\\s+(?<time>[0-9]{1,2}[/\\-][0-9]{1,2}[/\\-][0-9]{2,4}(?:\\s+[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)?)",
    "(?:txn|transaction)\\s+of\\s+(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?:on|using)\\s+(?:your\\s+)?SBI\\s+Credit\\s+(?<account>Card\\s+ending\\s+[0-9]{4})\\s+at\\s+(?<payee>.+?)\\s+(?:was|has\\s+been)\\s+declined"
  ],
  "fixtures": [
    {"name": "card_spend", "input": {"sender": "VM-SBICRD", "body": "Rs.1,299.00 spent on your SBI Credit Card ending 4321 at MEGA MART on 28/12/26. Trxn. not done by you? Report it in the SBI Card app."},
     "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "DEBIT", "amountPaise": 129900, "payee": "MEGA MART", "account": "SBI Card XX4321", "occurredAt": "SEEN"}},
    {"name": "card_spend_with_time", "input": {"sender": "VM-SBICRD", "body": "Rs.89.00 spent on your SBI Credit Card ending 4321 at CITY METRO on 27/12/26 18:42:10. Never share your OTP or CVV."},
     "expect": {"outcome": "MATCH", "amountPaise": 8900, "payee": "CITY METRO", "occurredAt": "2026-12-27T18:42"}},
    {"name": "card_declined", "input": {"sender": "VM-SBICRD", "body": "Your txn of Rs.5,000.00 on SBI Credit Card ending 4321 at GADGET HUB was declined due to incorrect details."},
     "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 500000, "payee": "GADGET HUB"}},
    {"name": "bill_due_not_txn", "input": {"sender": "VM-SBICRD", "body": "Your SBI Credit Card ending 4321 statement is ready. Total amount due Rs 8,450.00 is due on 05/01/27."},
     "expect": {"outcome": "NO_MATCH", "reason": "UPCOMING"}},
    {"name": "card_promo", "input": {"sender": "VM-SBICRD", "body": "Get up to Rs 2,000 cashback on your SBI Card this festive season! Limited period offer. T&C apply."},
     "expect": {"outcome": "NO_MATCH", "reason": "PROMO"}}
  ]
}
"""

internal const val SMS_MANDATE = """
{
  "id": "sms.mandate_debit", "app": "autopay", "version": 1, "channel": "NOTIFICATION", "confidence": 0.85,
  "packages": ["@sms"],
  "patterns": [
    "A/c\\s*(?<account>[Xx*]+[0-9]{4})\\s+(?:is\\s+|has\\s+been\\s+)?debited\\s+(?:by|for|with)\\s+(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)(?:\\s+on\\s+(?<time>[0-9]{1,2}[/\\-][0-9]{1,2}[/\\-][0-9]{2,4}))?\\s+towards\\s+(?<payee>.+?)\\s+for\\s+(?:e-?mandate|NACH|auto-?pay|standing\\s+instruction)",
    "(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+debited\\s+from\\s+A/c\\s*(?<account>[Xx*]+[0-9]{4})\\s+for\\s+UPI\\s+AutoPay(?:\\s+mandate)?\\s+(?:to|towards)\\s+(?<payee>\\S+?)\\.?\\s+UPI\\s+Ref\\.?\\s*(?:No\\.?)?\\s*(?<utr>[0-9]{12})"
  ],
  "fixtures": [
    {"name": "emandate_debit", "input": {"sender": "AD-SBIINB", "body": "Your A/c XX1234 debited by Rs.649.00 on 28-12-26 towards STREAMFLIX MEDIA for e-mandate UMRN SBIN7000000000123. -SBI"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 64900, "payee": "STREAMFLIX MEDIA", "account": "SBI XX1234", "occurredAt": "SEEN"}},
    {"name": "upi_autopay_with_next_date", "input": {"sender": "AD-SBIUPI", "body": "Rs.199.00 debited from A/c XX1234 for UPI AutoPay mandate to musicbox@ybl. UPI Ref 412345678908. Next debit scheduled on 28-01-27. -SBI"},
     "expect": {"outcome": "MATCH", "amountPaise": 19900, "vpa": "musicbox@ybl", "utr": "412345678908", "account": "SBI XX1234", "occurredAt": "SEEN"}},
    {"name": "pre_debit_notice", "input": {"sender": "AD-SBIINB", "body": "Rs 649.00 will be debited from your A/c XX1234 on 30-12-26 towards STREAMFLIX MEDIA for e-mandate. -SBI"},
     "expect": {"outcome": "NO_MATCH", "reason": "UPCOMING"}}
  ]
}
"""

internal const val SMS_SLICE = """
{
  "id": "sms.slice", "app": "slice", "version": 1, "channel": "NOTIFICATION", "confidence": 0.9,
  "packages": ["@sms"], "senders": ["slice|SLCEIT"], "accountDefault": "Slice",
  "patterns": [
    "(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?<dir>paid|sent|received)\\s+(?:to|from)\\s+(?<payee>.+?)\\s+(?:via|on|using|in)\\s+(?:your\\s+)?slice\\b[^.]*\\.?(?:\\s*UPI\\s+Ref(?:\\s*No)?\\.?:?\\s*(?<utr>[0-9]{12}))?",
    "(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+spent\\s+at\\s+(?<payee>.+?)\\s+using\\s+(?:your\\s+)?slice"
  ],
  "fixtures": [
    {"name": "slice_upi_paid", "input": {"sender": "JD-SLCEIT", "body": "₹250 paid to Chai Wala via slice UPI. UPI Ref: 412345678901"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 25000, "payee": "Chai Wala", "utr": "412345678901", "account": "Slice"}},
    {"name": "slice_received", "input": {"sender": "JD-SLCEIT", "body": "₹5,000 received from Neha Gupta in your slice account."},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 500000, "payee": "Neha Gupta", "account": "Slice"}},
    {"name": "slice_card", "input": {"sender": "JD-SLCEIT", "body": "₹899 spent at MEGA MART using your slice card."},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 89900, "payee": "MEGA MART", "account": "Slice"}},
    {"name": "slice_loan_promo", "input": {"sender": "JD-SLCEIT", "body": "You are pre-approved for an instant loan of up to ₹50,000 on slice. Apply now!"},
     "expect": {"outcome": "NO_MATCH", "reason": "PROMO"}}
  ]
}
"""

internal const val APP_SLICE = """
{
  "id": "app.slice", "app": "slice", "version": 1, "channel": "NOTIFICATION", "confidence": 0.9,
  "packages": ["indwin.c3.shareapp"], "accountDefault": "Slice",
  "patterns": [
    "(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?<dir>paid|sent|received)\\s+(?:to|from)\\s+(?<payee>.+?)(?=\\s+(?:via|on|using|in)\\b|[.,](?:\\s|$)|$)(?:[^0-9]*?UPI\\s+Ref(?:\\s*No)?\\.?:?\\s*(?<utr>[0-9]{12}))?",
    "(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+spent\\s+at\\s+(?<payee>.+?)(?=\\s+using\\b|[.,](?:\\s|$)|$)"
  ],
  "fixtures": [
    {"name": "paid", "input": {"sender": "Payment successful", "body": "₹250 paid to Chai Wala. UPI Ref: 412345678901"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 25000, "payee": "Chai Wala", "utr": "412345678901", "account": "Slice"}},
    {"name": "received", "input": {"sender": "Money received", "body": "₹5,000 received from Neha Gupta in your slice account"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 500000, "payee": "Neha Gupta"}},
    {"name": "reward_promo", "input": {"sender": "slice", "body": "Win up to ₹500 in rewards this weekend. Pay now with slice UPI"},
     "expect": {"outcome": "NO_MATCH", "reason": "PROMO"}}
  ]
}
"""

internal const val APP_GPAY = """
{
  "id": "app.gpay", "app": "gpay", "version": 1, "channel": "NOTIFICATION", "confidence": 0.85,
  "packages": ["com.google.android.apps.nbu.paisa.user"], "creditWords": "you|received",
  "patterns": [
    "You\\s+paid\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+to\\s+(?<payee>.+?)(?=[.,]|\\s+(?:via|using|from)\\b|$)",
    "^(?<payee>[^₹]+?)\\s+(?<dir>paid\\s+you|sent\\s+you)\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)",
    "(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+payment\\s+to\\s+(?<payee>.+?)\\s+(?:has\\s+)?failed"
  ],
  "fixtures": [
    {"name": "you_paid", "input": {"sender": "Google Pay", "body": "You paid ₹150 to Chai Wala"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 15000, "payee": "Chai Wala", "occurredAt": "SEEN"}},
    {"name": "paid_you", "input": {"sender": "Google Pay", "body": "Neha Gupta paid you ₹3,500.50"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 350050, "payee": "Neha Gupta"}},
    {"name": "failed", "input": {"sender": "Google Pay", "body": "₹600 payment to Mega Mart failed. Any money debited will be refunded."},
     "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 60000, "payee": "Mega Mart"}},
    {"name": "request_not_txn", "input": {"sender": "Google Pay", "body": "Ravi Kumar is requesting ₹500 for dinner"},
     "expect": {"outcome": "NO_MATCH", "reason": "REQUEST"}},
    {"name": "scratch_card_promo", "input": {"sender": "Google Pay", "body": "You won a scratch card! Get up to ₹100 cashback on your next bill payment"},
     "expect": {"outcome": "NO_MATCH", "reason": "PROMO"}}
  ]
}
"""

internal const val APP_PHONEPE = """
{
  "id": "app.phonepe", "app": "phonepe", "version": 1, "channel": "NOTIFICATION", "confidence": 0.85,
  "packages": ["com.phonepe.app"],
  "patterns": [
    "^(?<dir>Paid|Sent|Received)\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?:to|from)\\s+(?<payee>.+?)(?=\\s+(?:on|via|using|in\\s+your|from\\s+your)\\b|[.,](?:\\s|$)|$)",
    "(?:Payment|Transaction)\\s+of\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+to\\s+(?<payee>.+?)\\s+(?:has\\s+)?failed"
  ],
  "fixtures": [
    {"name": "paid", "input": {"sender": "Payment Successful", "body": "Paid ₹2,000 to Ravi Kumar"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 200000, "payee": "Ravi Kumar"}},
    {"name": "received", "input": {"sender": "Money Received", "body": "Received ₹5,000 from neha.g@ibl in your SBI account"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 500000, "vpa": "neha.g@ibl"}},
    {"name": "failed", "input": {"sender": "Payment Failed", "body": "Payment of ₹750 to Mega Mart failed"},
     "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 75000, "payee": "Mega Mart"}},
    {"name": "collect", "input": {"sender": "Collect request", "body": "Mega Mart has requested ₹999. Tap to pay"},
     "expect": {"outcome": "NO_MATCH", "reason": "REQUEST"}}
  ]
}
"""

internal const val APP_PAYTM = """
{
  "id": "app.paytm", "app": "paytm", "version": 1, "channel": "NOTIFICATION", "confidence": 0.85,
  "packages": ["net.one97.paytm"],
  "patterns": [
    "^(?<dir>Paid|Sent|Received)\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?:to|from)\\s+(?<payee>.+?)\\s+(?:from|in)\\s+(?:your\\s+)?(?<account>[A-Za-z ]*A/c\\s*[Xx*]+[0-9]{4})",
    "^(?<dir>Paid|Sent|Received)\\s+(?:₹|Rs\\.?)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?:to|from)\\s+(?<payee>.+?)(?=[.,](?:\\s|$)|$)"
  ],
  "fixtures": [
    {"name": "paid_with_account", "input": {"sender": "Paytm", "body": "Paid Rs.1,250 to Asha Verma from State Bank of India A/c XX1234"},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 125000, "payee": "Asha Verma", "account": "SBI XX1234"}},
    {"name": "received", "input": {"sender": "Paytm", "body": "Received Rs.500 from Neha Gupta in your SBI A/c XX1234"},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 50000, "payee": "Neha Gupta", "account": "SBI XX1234"}},
    {"name": "cashback_offer", "input": {"sender": "Paytm", "body": "Exclusive: flat ₹75 cashback on movie tickets today. Hurry!"},
     "expect": {"outcome": "NO_MATCH", "reason": "PROMO"}}
  ]
}
"""

internal const val SMS_GENERIC = """
{
  "id": "sms.generic", "app": "bank", "version": 1, "channel": "NOTIFICATION", "confidence": 0.6,
  "packages": ["@sms"], "senders": ["(?-i)^(?:[A-Z]{2}-)?[A-Z0-9]{5,9}(?:-[A-Z])?$"], "creditWords": "credit|received|deposit",
  "patterns": [
    "(?:A/c|Account|Acct)\\s*(?:no\\.?\\s*)?(?<account>[Xx*]+[0-9]{4})\\s+(?:is\\s+|has\\s+been\\s+)?(?<dir>debited|credited)\\s+(?:by|for|with)\\s+(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)(?:[^.]*?\\b(?:to|towards|by|from|at)\\s+(?<payee>[A-Za-z][A-Za-z0-9 .&'@_-]{1,40}?)(?=\\s+(?:on|Ref|UPI|Avl|via)\\b|\\.(?:\\s|$)|\\(|$))?(?:.*?(?:Ref(?:\\s*no)?|UTR|RRN)\\.?:?\\s*(?<utr>[0-9]{12}))?",
    "(?:₹|Rs\\.?|INR)\\s*(?<amount>[0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s+(?:has\\s+been\\s+|is\\s+|was\\s+)?(?<dir>debited|spent|withdrawn|credited|received|deposited)\\b(?:[^.]*?\\b(?:to|towards|at|from|by)\\s+(?<payee>[A-Za-z][A-Za-z0-9 .&'@_-]{1,40}?)(?=\\s+(?:on|Ref|UPI|Avl|via)\\b|\\.(?:\\s|$)|\\(|$))?(?:.*?(?:Ref(?:\\s*no)?|UTR|RRN)\\.?:?\\s*(?<utr>[0-9]{12}))?"
  ],
  "fixtures": [
    {"name": "other_bank_debit", "input": {"sender": "AX-HDFCBK", "body": "Acct XX9876 debited for Rs 2,400.00 on 28-12-26 to ravi.kumar@okhdfc. UPI Ref 412345678931."},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 240000, "vpa": "ravi.kumar@okhdfc", "utr": "412345678931", "account": "HDFC XX9876"}},
    {"name": "atm_withdrawal", "input": {"sender": "AD-SBIATM", "body": "Rs.2,000.00 withdrawn at ATM S1AB0123 from A/c XX1234 on 28Dec26."},
     "expect": {"outcome": "MATCH", "direction": "DEBIT", "amountPaise": 200000}},
    {"name": "refund_credit", "input": {"sender": "AX-MEGAMT", "body": "Rs 499.00 credited to your A/c XX1234 as refund from MEGA MART."},
     "expect": {"outcome": "MATCH", "direction": "CREDIT", "amountPaise": 49900}},
    {"name": "personal_contact_ignored", "input": {"sender": "Ravi Kumar", "body": "Rs 500 credited? Check and tell me"},
     "expect": {"outcome": "NO_MATCH"}},
    {"name": "delivery_otp", "input": {"sender": "AX-QKDLVR", "body": "Your order of Rs 349 is out for delivery. Share OTP 5521 with the delivery partner."},
     "expect": {"outcome": "NO_MATCH", "reason": "OTP"}}
  ]
}
"""

object BundledNotificationTemplates {
    /** Order matters: specific templates first, the generic SMS fallback last. */
    val all: List<String> = listOf(
        SMS_UPI_REVERSAL, SMS_SBI_UPI, SMS_BANK_TRANSFER_CREDIT, SMS_SBI_CARD, SMS_MANDATE, SMS_SLICE,
        APP_SLICE, APP_GPAY, APP_PHONEPE, APP_PAYTM, SMS_GENERIC,
    )
}
