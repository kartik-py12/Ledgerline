package app.ledgerline.parse.screen.rules

// Synthetic layout modelled on a typical UPI result screen. View ids and wording are guesses:
// the real Slice app must be checked on the phone (see parse/README.md, "Verify on device").
internal const val SLICE_RULE = """
{
  "id": "slice.payment_result", "app": "slice", "version": 1, "confidence": 0.9,
  "packages": ["indwin.c3.shareapp"],
  "successMarkers": ["Payment successful", "Paid successfully"],
  "failureMarkers": ["Payment failed", "Transaction failed", "\\bdeclined\\b"],
  "pendingMarkers": ["Payment pending", "Payment processing", "Awaiting confirmation"],
  "creditMarkers": ["^Received from", "Money received"],
  "excludeMarkers": ["^Enter amount", "Request money", "is requesting"],
  "accountDefault": "Slice",
  "fields": {
    "amount": [{"viewId": "tv_amount"}, {"regex": "(₹\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}],
    "payee": [{"viewId": "tv_payee_name"}, {"afterLabel": "^(?:Paid to|To|Received from)$"}, {"regex": "^(?:Paid to|To)\\s+(.+)$"}],
    "vpa": [{"viewId": "tv_payee_vpa"}, {"regex": "([A-Za-z0-9][A-Za-z0-9.\\-_]{1,255}@[A-Za-z][A-Za-z0-9]{1,63})"}],
    "utr": [{"afterLabel": "^(?:UTR|UPI Ref(?:erence)? No\\.?)"}, {"regex": "UTR[^0-9]{0,10}([0-9]{12})"}],
    "account": [{"regex": "^(?:Paid from|Debited from)\\s+(.+)$"}],
    "time": [{"viewId": "tv_txn_time"}, {}]
  },
  "fixtures": [
    {"name": "success", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "direction": "DEBIT", "amountPaise": 25000,
      "payee": "Chai Wala", "vpa": "chai.wala@okaxis", "utr": "412345678901", "account": "Slice", "occurredAt": "2026-12-28T10:42"},
     "root": {"c": "android.widget.FrameLayout", "ch": [
       {"id": "indwin.c3.shareapp:id/iv_tick", "d": "Success"},
       {"id": "indwin.c3.shareapp:id/tv_status", "t": "Payment successful"},
       {"id": "indwin.c3.shareapp:id/tv_amount", "t": "₹250"},
       {"c": "android.widget.LinearLayout", "ch": [
         {"t": "Paid to"},
         {"id": "indwin.c3.shareapp:id/tv_payee_name", "t": "Chai Wala"},
         {"id": "indwin.c3.shareapp:id/tv_payee_vpa", "t": "chai.wala@okaxis"}]},
       {"id": "indwin.c3.shareapp:id/tv_txn_time", "t": "28 Dec 2026, 10:42 am"},
       {"t": "UTR"}, {"t": "412345678901"},
       {"t": "Paid from slice UPI"},
       {"c": "android.widget.Button", "t": "Done"}]}},
    {"name": "success_no_ids_large_amount", "expect": {"outcome": "MATCH", "status": "CONFIRMED", "amountPaise": 12345650,
      "payee": "Asha Verma", "utr": "412345678911", "occurredAt": "SEEN"},
     "root": {"ch": [
       {"t": "Paid successfully"}, {"t": "₹1,23,456.50"}, {"t": "To Asha Verma"},
       {"t": "UTR: 412345678911"}]}},
    {"name": "failure", "expect": {"outcome": "MATCH", "status": "FAILED", "amountPaise": 120000, "payee": "Asha Verma"},
     "root": {"ch": [
       {"id": "indwin.c3.shareapp:id/tv_status", "t": "Payment failed"},
       {"id": "indwin.c3.shareapp:id/tv_amount", "t": "₹1,200"},
       {"t": "Paid to"}, {"id": "indwin.c3.shareapp:id/tv_payee_name", "t": "Asha Verma"},
       {"t": "If money was debited, it will be refunded in 3-5 days"}]}},
    {"name": "pending", "expect": {"outcome": "MATCH", "status": "PENDING", "amountPaise": 49900, "vpa": "mega.mart@okhdfc"},
     "root": {"ch": [
       {"t": "Payment pending"}, {"id": "indwin.c3.shareapp:id/tv_amount", "t": "₹499.00"},
       {"id": "indwin.c3.shareapp:id/tv_payee_vpa", "t": "mega.mart@okhdfc"},
       {"t": "We'll update you once the bank confirms"}]}},
    {"name": "home_not_payment", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Hi Asha"}, {"t": "slice UPI"}, {"t": "Scan & pay"}, {"t": "Pay contacts"},
       {"t": "Recent"}, {"t": "Chai Wala"}, {"t": "₹250"}, {"t": "Paid · 28 Dec"}]}},
    {"name": "pin_screen_never_read", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Payment successful"}, {"t": "₹250"}, {"t": "To Chai Wala"}, {"t": "UTR 412345678901"},
       {"c": "android.widget.EditText", "pw": true, "t": "1234"}]}},
    {"name": "amount_entry_excluded", "expect": {"outcome": "NO_MATCH"},
     "root": {"ch": [
       {"t": "Paying Chai Wala"}, {"t": "chai.wala@okaxis"}, {"t": "Enter amount"}, {"t": "₹250"}, {"t": "Pay"}]}},
    {"name": "markers_without_fields", "expect": {"outcome": "EXTRACTION_FAILED"},
     "root": {"ch": [{"t": "Payment successful"}, {"t": "Done"}]}}
  ]
}
"""
