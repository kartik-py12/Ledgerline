package app.ledgerline.parse.screen.rules

// Synthetic layout. BHIM shows "Transaction Successful" with a "UPI Ref. ID" (the 12-digit UTR)
// and the debited bank as "SBI - XX1234". Real wording must be checked on the phone.
internal const val BHIM_RULE = """
{
  "id": "bhim.payment_result", "app": "bhim", "version": 1, "confidence": 0.9,
  "packages": ["in.org.npci.upiapp"],
  "successMarkers": ["Transaction Successful", "Payment Successful", "Money Sent Successfully"],
  "failureMarkers": ["Transaction Failed", "Payment Failed", "\\bdeclined\\b"],
  "pendingMarkers": ["Transaction Pending", "Payment Pending", "Transaction Submitted"],
  "creditMarkers": ["^Received from", "^Money Received"],
  "excludeMarkers": ["^Enter Amount", "^Request Money", "is requesting", "Collect Request", "^Pending Requests"],
  "fields": {
    "amount": [{"viewId": "tv_amount"}, {"regex": "((?:₹|Rs\\.?)\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}],
    "payee": [{"afterLabel": "^(?:Paid to|Sent to|Received from)$"}, {"regex": "^(?:Paid to|Sent to|Received from)[:\\s]+(.+)$"}],
    "vpa": [{"regex": "([A-Za-z0-9][A-Za-z0-9.\\-_]{1,255}@[A-Za-z][A-Za-z0-9]{1,63})"}],
    "utr": [{"afterLabel": "^UPI Ref\\.? (?:ID|No\\.?)"}, {"regex": "UPI Ref[^0-9\\n]{0,12}([0-9]{12})"}],
    "account": [{"afterLabel": "^(?:Debited from|Credited to|From Account)$"}, {"regex": "^(?:Debited from|From)[:\\s]+(.*[Xx*]{2,}[0-9]{4})$"}],
    "time": [{}]
  },
  "fixtures": [
    {"name": "success", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "DEBIT", "amountPaise": 34000,
      "payee": "Fresh Veggies", "vpa": "fresh.veggies@upi", "utr": "412345678906", "account": "SBI XX1234", "occurredAt": "2026-12-28T08:55"},
     "root": {"ch": [
       {"t": "Transaction Successful"},
       {"id": "in.org.npci.upiapp:id/tv_amount", "t": "₹340.00"},
       {"t": "Paid to"}, {"t": "Fresh Veggies"}, {"t": "fresh.veggies@upi"},
       {"t": "Debited from"}, {"t": "SBI - XX1234"},
       {"t": "UPI Ref. ID"}, {"t": "412345678906"},
       {"t": "28 Dec 2026, 08:55 AM"}]}},
    {"name": "received", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "CREDIT", "amountPaise": 100000,
      "payee": "Asha Verma", "utr": "412345678916"},
     "root": {"ch": [
       {"t": "Transaction Successful"}, {"t": "₹1,000.00"}, {"t": "Received from"}, {"t": "Asha Verma"},
       {"t": "UPI Ref. ID: 412345678916"}]}},
    {"name": "failure", "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 20000},
     "root": {"ch": [
       {"t": "Transaction Failed"}, {"t": "₹200.00"}, {"t": "Paid to"}, {"t": "Chai Wala"},
       {"t": "Transaction declined by remitter bank"}]}},
    {"name": "pending", "expect": {"outcome": "MATCH", "status": "PENDING", "amountPaise": 55000, "vpa": "ravi.kumar@upi"},
     "root": {"ch": [
       {"t": "Transaction Pending"}, {"t": "₹550.00"}, {"t": "Paid to"}, {"t": "ravi.kumar@upi"}]}},
    {"name": "collect_request_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Pending Requests"}, {"t": "Mega Mart is requesting ₹999.00"}, {"t": "Decline"}, {"t": "Pay"}]}},
    {"name": "home_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Send Money"}, {"t": "Scan & Pay"}, {"t": "Check Balance"}, {"t": "Transactions"}]}}
  ]
}
"""
