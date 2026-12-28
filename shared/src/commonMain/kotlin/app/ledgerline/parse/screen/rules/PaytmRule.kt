package app.ledgerline.parse.screen.rules

// Synthetic layout. Real Paytm view ids and wording must be checked on the phone.
internal const val PAYTM_RULE = """
{
  "id": "paytm.payment_result", "app": "paytm", "version": 1, "confidence": 0.9,
  "packages": ["net.one97.paytm"],
  "successMarkers": ["Paid Successfully", "Payment Successful", "Money Sent Successfully", "Received Successfully"],
  "failureMarkers": ["Payment Failed", "Transaction Failed", "\\bdeclined\\b"],
  "pendingMarkers": ["Payment Pending", "Payment in Progress", "confirming with your bank"],
  "creditMarkers": ["Received Successfully", "^Received from", "Money Received"],
  "excludeMarkers": ["^Enter Amount", "^Request Money", "is requesting", "^Add a message"],
  "fields": {
    "amount": [{"viewId": "txn_amount"}, {"regex": "(₹\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}],
    "payee": [{"viewId": "payee_name"}, {"regex": "^(?:to|from)\\s+(.+)$"}],
    "vpa": [{"viewId": "payee_vpa"}, {"regex": "([A-Za-z0-9][A-Za-z0-9.\\-_]{1,255}@[A-Za-z][A-Za-z0-9]{1,63})"}],
    "utr": [{"afterLabel": "^UPI Ref(?:erence)? No\\.?"}, {"regex": "UPI Ref[^0-9\\n]{0,12}([0-9]{12})"}],
    "account": [{"viewId": "bank_account"}, {"regex": "^(?:From|To)[:\\s]+(.*(?:XX|xx|\\*\\*)[0-9]{4})$"}],
    "time": [{"viewId": "txn_time"}, {}]
  },
  "fixtures": [
    {"name": "success", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "DEBIT", "amountPaise": 125000,
      "payee": "Asha Verma", "vpa": "asha.verma@ptyes", "utr": "412345678902", "account": "SBI XX1234", "occurredAt": "2026-12-28T10:41"},
     "root": {"c": "android.widget.FrameLayout", "ch": [
       {"t": "Paid Successfully"},
       {"id": "net.one97.paytm:id/txn_amount", "t": "₹1,250"},
       {"id": "net.one97.paytm:id/payee_name", "t": "to Asha Verma"},
       {"id": "net.one97.paytm:id/payee_vpa", "t": "asha.verma@ptyes"},
       {"id": "net.one97.paytm:id/bank_account", "t": "From: State Bank of India XX1234"},
       {"t": "UPI Ref No: 412345678902"},
       {"id": "net.one97.paytm:id/txn_time", "t": "28 Dec, 10:41 AM"},
       {"t": "Never share your UPI PIN or OTP with anyone"},
       {"c": "android.widget.Button", "t": "Share"}]}},
    {"name": "received", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "CREDIT", "amountPaise": 50000,
      "payee": "Neha Gupta", "utr": "412345678912", "occurredAt": "2026-12-27T21:05"},
     "root": {"ch": [
       {"t": "Received Successfully"}, {"id": "net.one97.paytm:id/txn_amount", "t": "₹500"},
       {"id": "net.one97.paytm:id/payee_name", "t": "from Neha Gupta"},
       {"t": "UPI Ref No."}, {"t": "412345678912"},
       {"id": "net.one97.paytm:id/txn_time", "t": "27 Dec, 09:05 PM"}]}},
    {"name": "failure", "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 49900, "payee": "Mega Mart"},
     "root": {"ch": [
       {"t": "Payment Failed"}, {"id": "net.one97.paytm:id/txn_amount", "t": "₹499"},
       {"id": "net.one97.paytm:id/payee_name", "t": "to Mega Mart"}, {"t": "Reason: Bank server is busy"}]}},
    {"name": "pending", "expect": {"outcome": "MATCH", "status": "PENDING", "amountPaise": 30000, "payee": "Ravi Kumar"},
     "root": {"ch": [
       {"t": "Payment Pending"}, {"id": "net.one97.paytm:id/txn_amount", "t": "₹300"},
       {"id": "net.one97.paytm:id/payee_name", "t": "to Ravi Kumar"}, {"t": "We are confirming with your bank"}]}},
    {"name": "amount_entry_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Paying Asha Verma"}, {"t": "asha.verma@ptyes"}, {"id": "net.one97.paytm:id/amount_input", "c": "android.widget.EditText", "t": "₹"},
       {"t": "Enter Amount"}, {"t": "Add a message"}, {"t": "Proceed Securely"}]}},
    {"name": "passbook_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Balance & History"}, {"t": "Paid to Asha Verma"}, {"t": "- ₹1,250"}, {"t": "Received from Neha Gupta"}, {"t": "+ ₹500"}]}},
    {"name": "cashback_offer_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Get up to ₹100 cashback"}, {"t": "on your first electricity bill payment"}, {"t": "Pay Now"}]}}
  ]
}
"""
