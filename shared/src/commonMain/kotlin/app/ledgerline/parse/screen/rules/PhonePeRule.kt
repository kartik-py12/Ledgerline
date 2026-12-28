package app.ledgerline.parse.screen.rules

// Synthetic layout. PhonePe shows its own alphanumeric "Transaction ID" and, separately, the
// 12-digit UTR; only the UTR is used. Real view ids and wording must be checked on the phone.
internal const val PHONEPE_RULE = """
{
  "id": "phonepe.payment_result", "app": "phonepe", "version": 1, "confidence": 0.9,
  "packages": ["com.phonepe.app"],
  "successMarkers": ["Transaction Successful", "Payment Successful"],
  "failureMarkers": ["Transaction Failed", "Payment Failed", "\\bdeclined\\b"],
  "pendingMarkers": ["Transaction Pending", "Payment Pending", "awaiting confirmation"],
  "creditMarkers": ["^Received from", "^Credited to"],
  "excludeMarkers": ["^Enter amount", "^Request Money", "is requesting", "Collect request"],
  "fields": {
    "amount": [{"viewId": "tv_amount"}, {"regex": "(₹\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}],
    "payee": [{"afterLabel": "^(?:Paid to|Received from)$"}, {"regex": "^(?:Paid to|Received from)\\s+(.+)$"}],
    "vpa": [{"regex": "([A-Za-z0-9][A-Za-z0-9.\\-_]{1,255}@[A-Za-z][A-Za-z0-9]{1,63})"}],
    "utr": [{"regex": "UTR[:\\s]*([0-9]{12})"}],
    "account": [{"regex": "^(?:Debited from|Credited to)\\n((?:.+\\n)?.*[Xx*]{2,}[0-9]{4})$"}],
    "time": [{"regex": "([0-9]{1,2}:[0-9]{2}\\s*[ap]m on [0-9]{1,2} [A-Za-z]{3} [0-9]{4})"}, {}]
  },
  "fixtures": [
    {"name": "success", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "DEBIT", "amountPaise": 200000,
      "payee": "Ravi Kumar", "vpa": "ravi.kumar@ybl", "utr": "412345678903", "account": "SBI XX1234", "occurredAt": "2026-12-28T10:40"},
     "root": {"ch": [
       {"t": "Transaction Successful"},
       {"t": "10:40 am on 28 Dec 2026"},
       {"c": "android.widget.LinearLayout", "ch": [
         {"t": "Paid to"}, {"t": "Ravi Kumar"}, {"t": "ravi.kumar@ybl"},
         {"id": "com.phonepe.app:id/tv_amount", "t": "₹2,000"}]},
       {"t": "Transfer Details"},
       {"t": "Transaction ID"}, {"t": "T2612281040123456789"},
       {"t": "Debited from"}, {"t": "State Bank of India"}, {"t": "XXXXXXXX1234"},
       {"t": "UTR: 412345678903"},
       {"t": "Send Again"}, {"t": "View History"}]}},
    {"name": "received", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "CREDIT", "amountPaise": 500000,
      "payee": "Neha Gupta", "vpa": "neha.g@ibl", "utr": "412345678913", "account": "XX1234", "occurredAt": "2026-12-26T19:15"},
     "root": {"ch": [
       {"t": "Transaction Successful"}, {"t": "07:15 pm on 26 Dec 2026"},
       {"t": "Received from"}, {"t": "Neha Gupta"}, {"t": "neha.g@ibl"}, {"t": "₹5,000"},
       {"t": "Credited to"}, {"t": "XXXXXX1234"}, {"t": "UTR: 412345678913"}]}},
    {"name": "failure", "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 75000, "payee": "Mega Mart"},
     "root": {"ch": [
       {"t": "Transaction Failed"}, {"t": "Paid to"}, {"t": "Mega Mart"}, {"t": "₹750"},
       {"t": "Any amount debited will be refunded"}]}},
    {"name": "pending", "expect": {"outcome": "MATCH", "status": "PENDING", "amountPaise": 9900, "vpa": "fresh.veggies@ybl"},
     "root": {"ch": [
       {"t": "Transaction Pending"}, {"t": "Paid to"}, {"t": "fresh.veggies@ybl"}, {"t": "₹99"}]}},
    {"name": "home_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Money Transfers"}, {"t": "To Mobile Number"}, {"t": "To Bank/UPI ID"}, {"t": "To Self Account"},
       {"t": "Check Balance"}, {"t": "Recharge & Pay Bills"}, {"t": "Ravi Kumar"}, {"t": "₹2,000 · Paid"}]}},
    {"name": "collect_request_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Ravi Kumar is requesting ₹500"}, {"t": "ravi.kumar@ybl"}, {"t": "Collect request expires in 10 min"},
       {"t": "Decline"}, {"t": "Pay"}]}}
  ]
}
"""
