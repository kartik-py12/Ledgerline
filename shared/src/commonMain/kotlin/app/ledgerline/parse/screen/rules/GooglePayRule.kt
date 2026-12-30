package app.ledgerline.parse.screen.rules

// Synthetic layout. Google Pay shows a 12-digit "UPI transaction ID" and a separate
// alphanumeric "Google transaction ID"; only the UPI one is a UTR. "Completed" alone is too
// weak a marker, so requireAll asks for the UPI/Google transaction ID label too.
internal const val GPAY_RULE = """
{
  "id": "gpay.payment_result", "app": "gpay", "version": 1, "confidence": 0.9,
  "packages": ["com.google.android.apps.nbu.paisa.user"],
  "successMarkers": ["^Completed$", "^Paid$", "^Received$", "Payment successful"],
  "failureMarkers": ["^Failed$", "Payment failed", "\\bdeclined\\b"],
  "pendingMarkers": ["^Processing$", "^Pending$", "Payment pending"],
  "creditMarkers": ["^Received$", "^From\\s"],
  "excludeMarkers": ["^Enter amount", "^Request$", "is requesting", "Request money"],
  "requireAll": ["UPI transaction ID|Google transaction ID"],
  "fields": {
    "amount": [{"viewId": "amount_text"}, {"regex": "(₹\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}],
    "payee": [{"viewId": "counterparty_name"}, {"regex": "^(?:To|From)[:\\s]+(.+)$"}],
    "vpa": [{"viewId": "counterparty_vpa"}, {"regex": "([A-Za-z0-9][A-Za-z0-9.\\-_]{1,255}@[A-Za-z][A-Za-z0-9]{1,63})"}],
    "utr": [{"afterLabel": "^UPI transaction ID"}],
    "account": [{"viewId": "account_text"}],
    "time": [{"viewId": "timestamp"}, {}]
  },
  "fixtures": [
    {"name": "success", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "DEBIT", "amountPaise": 15000,
      "payee": "Chai Wala", "vpa": "chai.wala@okaxis", "utr": "412345678904", "account": "SBI XX1234", "occurredAt": "2026-12-28T10:38"},
     "root": {"ch": [
       {"id": "com.google.android.apps.nbu.paisa.user:id/amount_text", "t": "₹150"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/status_text", "t": "Completed"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/timestamp", "t": "28 Dec 2026, 10:38 am"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/counterparty_name", "t": "To Chai Wala"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/counterparty_vpa", "t": "chai.wala@okaxis"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/account_text", "t": "State Bank of India ••1234"},
       {"t": "UPI transaction ID"}, {"t": "412345678904"},
       {"t": "Google transaction ID"}, {"t": "CICAgKDk9abcdEF"}]}},
    {"name": "received", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "CREDIT", "amountPaise": 350050,
      "payee": "Neha Gupta", "utr": "412345678914", "account": "SBI XX1234", "occurredAt": "2026-12-28T09:02"},
     "root": {"ch": [
       {"id": "com.google.android.apps.nbu.paisa.user:id/amount_text", "t": "₹3,500.50"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/status_text", "t": "Received"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/timestamp", "t": "Today, 9:02 am"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/counterparty_name", "t": "From Neha Gupta"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/account_text", "t": "State Bank of India ••1234"},
       {"t": "UPI transaction ID"}, {"t": "412345678914"}]}},
    {"name": "failure", "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 60000},
     "root": {"ch": [
       {"id": "com.google.android.apps.nbu.paisa.user:id/amount_text", "t": "₹600"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/status_text", "t": "Failed"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/counterparty_name", "t": "To Mega Mart"},
       {"t": "Google transaction ID"}, {"t": "CICAgKDk9zzzzZZ"}]}},
    {"name": "pending", "expect": {"outcome": "MATCH", "status": "PENDING", "amountPaise": 22000, "payee": "Ravi Kumar"},
     "root": {"ch": [
       {"id": "com.google.android.apps.nbu.paisa.user:id/amount_text", "t": "₹220"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/status_text", "t": "Processing"},
       {"id": "com.google.android.apps.nbu.paisa.user:id/counterparty_name", "t": "To Ravi Kumar"},
       {"t": "Google transaction ID"}, {"t": "CICAgKDk9yyyyYY"}]}},
    {"name": "chat_thread_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Chai Wala"}, {"t": "₹150"}, {"t": "Paid"}, {"t": "28 Dec"}, {"t": "Pay"}, {"t": "Request"}]}},
    {"name": "home_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Scan any QR code"}, {"t": "Pay phone number"}, {"t": "Bank transfer"}, {"t": "Completed"}, {"t": "Rewards"}]}}
  ]
}
"""
