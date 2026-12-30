package app.ledgerline.parse.screen.rules

// Synthetic layout. YONO SBI shows UPI payments and bank transfers (IMPS/NEFT) on a result page
// headed "Transaction Successful" with a "Reference No." line. IMPS references are also 12 digits,
// so the UTR field holds whichever reference the bank printed. Real wording must be checked on
// the phone.
internal const val YONO_RULE = """
{
  "id": "yono.payment_result", "app": "yono_sbi", "version": 1, "confidence": 0.88,
  "packages": ["com.sbi.lotusintouch"],
  "successMarkers": ["Transaction Successful", "Your transaction is successful", "Fund transfer successful", "Payment Successful"],
  "failureMarkers": ["Transaction Failed", "Transaction Unsuccessful", "Payment Failed", "\\bdeclined\\b", "could not be processed"],
  "pendingMarkers": ["Transaction Pending", "Transaction under process", "Transaction in progress"],
  "creditMarkers": ["^Received from", "credited to your account"],
  "excludeMarkers": ["^Enter Amount", "^Add Payee", "^Review Details", "^Confirm Transfer", "is requesting", "^Account Statement", "^Mini Statement"],
  "accountDefault": "SBI",
  "fields": {
    "amount": [{"afterLabel": "^Amount$"}, {"regex": "^Amount[:\\s]+((?:₹|Rs\\.?|INR)\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}, {"regex": "((?:₹|Rs\\.?|INR)\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}],
    "payee": [{"afterLabel": "^(?:To|Payee Name|Beneficiary Name|Paid to)$"}, {"regex": "^(?:Payee Name|Beneficiary Name|Paid to)[:\\s]+(.+)$"}],
    "vpa": [{"afterLabel": "^(?:Payee VPA|UPI ID|VPA)$"}, {"regex": "([A-Za-z0-9][A-Za-z0-9.\\-_]{1,255}@[A-Za-z][A-Za-z0-9]{1,63})"}],
    "utr": [{"afterLabel": "^(?:Reference No\\.?|Ref(?:erence)? Number|UTR(?: No\\.?)?|Transaction Reference(?: No\\.?)?)"}],
    "account": [{"afterLabel": "^(?:From Account|Debit Account|Debited from)$"}, {"regex": "^(?:From Account|Debit Account)[:\\s]+(.+)$"}],
    "time": [{"afterLabel": "^(?:Date(?: & Time)?|Transaction Date)$"}, {}]
  },
  "fixtures": [
    {"name": "success", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "DEBIT", "amountPaise": 450000,
      "payee": "Asha Verma", "vpa": "asha.verma@oksbi", "utr": "412345678905", "account": "SBI XX1234", "occurredAt": "2026-12-28T10:20"},
     "root": {"ch": [
       {"t": "Transaction Successful"},
       {"t": "Amount"}, {"t": "₹ 4,500.00"},
       {"t": "To"}, {"t": "Asha Verma"},
       {"t": "Payee VPA"}, {"t": "asha.verma@oksbi"},
       {"t": "From Account"}, {"t": "XXXXXXX1234"},
       {"t": "Reference No."}, {"t": "412345678905"},
       {"t": "Date & Time"}, {"t": "28/12/2026 10:20:15"},
       {"t": "Go to Home"}]}},
    {"name": "imps_transfer", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "amountPaise": 1000000,
      "payee": "Ravi Kumar", "utr": "636212345678", "account": "SBI XX1234", "occurredAt": "2026-12-27T18:05"},
     "root": {"ch": [
       {"t": "Fund transfer successful"},
       {"t": "Amount: INR 10,000.00"},
       {"t": "Beneficiary Name: Ravi Kumar"},
       {"t": "Debit Account: XXXXXXX1234"},
       {"t": "Reference No.: 636212345678"},
       {"t": "Date: 27-Dec-2026 06:05 PM"}]}},
    {"name": "failure", "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 80000},
     "root": {"ch": [
       {"t": "Transaction Failed"}, {"t": "Amount"}, {"t": "₹ 800.00"}, {"t": "To"}, {"t": "Mega Mart"},
       {"t": "Your transaction could not be processed. Please try again."}]}},
    {"name": "pending", "expect": {"outcome": "MATCH", "status": "PENDING", "amountPaise": 150000, "payee": "Neha Gupta"},
     "root": {"ch": [
       {"t": "Transaction Pending"}, {"t": "Amount"}, {"t": "₹ 1,500.00"}, {"t": "To"}, {"t": "Neha Gupta"},
       {"t": "Reference No."}, {"t": "412345678915"}]}},
    {"name": "review_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Review Details"}, {"t": "Amount"}, {"t": "₹ 4,500.00"}, {"t": "To"}, {"t": "Asha Verma"}, {"t": "Confirm"}]}},
    {"name": "statement_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Mini Statement"}, {"t": "28-Dec UPI/412345678905/Asha"}, {"t": "4,500.00 Dr"}, {"t": "Transaction Successful"}]}}
  ]
}
"""
