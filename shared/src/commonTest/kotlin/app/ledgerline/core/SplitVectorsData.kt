package app.ledgerline.core

// Generated copy of docs/vectors/splits.json. Regenerate both together; never edit by hand.
internal const val SPLIT_VECTORS_JSON: String = """
{
  "version": 1,
  "description": "Shared split vectors. The Kotlin app (app.ledgerline.core.split.Splits) and the TypeScript sharing server must both produce every expected value here.",
  "rules": [
    "Money is integer paise. Weights are integers: shares (0..1000000), percent in basis points (100% = 10000, must sum to exactly 10000), exact paise (must sum to the total). A weight missing for a listed member is 0.",
    "Weighted part = floor(total * weight / sumOfWeights). Leftover paise go one each to the first members, in the order of the members list, whose weight is above zero.",
    "Equal = every listed member has weight 1.",
    "Totals are 0..100000000000 paise; use BigInt (or exact integer math) for total * weight on the server.",
    "Balance = paid minus owed, plus settlements paid out, minus settlements received. Positive means the group owes that member. Balances sum to zero.",
    "Simplify: while any balance is non-zero, the member with the largest positive balance (creditor) and the member with the most negative balance (debtor) are picked, ties to the member earlier in the group's members list; the debtor pays min(creditor balance, -debtor balance).",
    "Errors are reported by code: EMPTY_MEMBERS, DUPLICATE_MEMBER, NEGATIVE_TOTAL, NEGATIVE_WEIGHT, ZERO_WEIGHTS, PERCENT_SUM, EXACT_SUM, UNKNOWN_MEMBER, OVERFLOW, UNBALANCED, BAD_PAYERS. Validation order: members empty, duplicate members, negative total, total above cap, unknown member in weights, negative weight, weight above max, then the method's sum check."
  ],
  "allocations": [
    {
      "name": "equal ₹10 among 3: first member takes the extra paisa",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "equal",
      "expected": [
        {
          "memberId": "asha",
          "paise": 334
        },
        {
          "memberId": "ravi",
          "paise": 333
        },
        {
          "memberId": "neha",
          "paise": 333
        }
      ]
    },
    {
      "name": "equal ₹1 among 3",
      "totalPaise": 100,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "equal",
      "expected": [
        {
          "memberId": "asha",
          "paise": 34
        },
        {
          "memberId": "ravi",
          "paise": 33
        },
        {
          "memberId": "neha",
          "paise": 33
        }
      ]
    },
    {
      "name": "equal zero",
      "totalPaise": 0,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "equal",
      "expected": [
        {
          "memberId": "asha",
          "paise": 0
        },
        {
          "memberId": "ravi",
          "paise": 0
        }
      ]
    },
    {
      "name": "equal 1 paisa among 4",
      "totalPaise": 1,
      "members": [
        "me",
        "asha",
        "ravi",
        "neha"
      ],
      "method": "equal",
      "expected": [
        {
          "memberId": "me",
          "paise": 1
        },
        {
          "memberId": "asha",
          "paise": 0
        },
        {
          "memberId": "ravi",
          "paise": 0
        },
        {
          "memberId": "neha",
          "paise": 0
        }
      ]
    },
    {
      "name": "equal 3 paise among 4",
      "totalPaise": 3,
      "members": [
        "me",
        "asha",
        "ravi",
        "neha"
      ],
      "method": "equal",
      "expected": [
        {
          "memberId": "me",
          "paise": 1
        },
        {
          "memberId": "asha",
          "paise": 1
        },
        {
          "memberId": "ravi",
          "paise": 1
        },
        {
          "memberId": "neha",
          "paise": 0
        }
      ]
    },
    {
      "name": "equal ₹200 among 4, exact",
      "totalPaise": 20000,
      "members": [
        "me",
        "asha",
        "ravi",
        "neha"
      ],
      "method": "equal",
      "expected": [
        {
          "memberId": "me",
          "paise": 5000
        },
        {
          "memberId": "asha",
          "paise": 5000
        },
        {
          "memberId": "ravi",
          "paise": 5000
        },
        {
          "memberId": "neha",
          "paise": 5000
        }
      ]
    },
    {
      "name": "equal single member",
      "totalPaise": 12345,
      "members": [
        "me"
      ],
      "method": "equal",
      "expected": [
        {
          "memberId": "me",
          "paise": 12345
        }
      ]
    },
    {
      "name": "shares 2:1:1",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "shares",
      "weights": {
        "asha": 2,
        "ravi": 1,
        "neha": 1
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 500
        },
        {
          "memberId": "ravi",
          "paise": 250
        },
        {
          "memberId": "neha",
          "paise": 250
        }
      ]
    },
    {
      "name": "shares 1:1:1 with remainder",
      "totalPaise": 1001,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "shares",
      "weights": {
        "asha": 1,
        "ravi": 1,
        "neha": 1
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 334
        },
        {
          "memberId": "ravi",
          "paise": 334
        },
        {
          "memberId": "neha",
          "paise": 333
        }
      ]
    },
    {
      "name": "shares: zero-weight first member never gets the remainder",
      "totalPaise": 101,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "shares",
      "weights": {
        "asha": 0,
        "ravi": 1,
        "neha": 1
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 0
        },
        {
          "memberId": "ravi",
          "paise": 51
        },
        {
          "memberId": "neha",
          "paise": 50
        }
      ]
    },
    {
      "name": "shares: missing member counts as zero",
      "totalPaise": 999,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "shares",
      "weights": {
        "ravi": 2,
        "neha": 1
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 0
        },
        {
          "memberId": "ravi",
          "paise": 666
        },
        {
          "memberId": "neha",
          "paise": 333
        }
      ]
    },
    {
      "name": "shares 3:7 on ₹1 crore",
      "totalPaise": 1000000000,
      "members": [
        "me",
        "asha"
      ],
      "method": "shares",
      "weights": {
        "me": 3,
        "asha": 7
      },
      "expected": [
        {
          "memberId": "me",
          "paise": 300000000
        },
        {
          "memberId": "asha",
          "paise": 700000000
        }
      ]
    },
    {
      "name": "shares 1:2:3:4 odd total",
      "totalPaise": 99997,
      "members": [
        "me",
        "asha",
        "ravi",
        "neha"
      ],
      "method": "shares",
      "weights": {
        "me": 1,
        "asha": 2,
        "ravi": 3,
        "neha": 4
      },
      "expected": [
        {
          "memberId": "me",
          "paise": 10000
        },
        {
          "memberId": "asha",
          "paise": 20000
        },
        {
          "memberId": "ravi",
          "paise": 29999
        },
        {
          "memberId": "neha",
          "paise": 39998
        }
      ]
    },
    {
      "name": "percent 33.33/33.33/33.34",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "percent",
      "weights": {
        "asha": 3333,
        "ravi": 3333,
        "neha": 3334
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 334
        },
        {
          "memberId": "ravi",
          "paise": 333
        },
        {
          "memberId": "neha",
          "paise": 333
        }
      ]
    },
    {
      "name": "percent 50/25/25 with remainder",
      "totalPaise": 99999,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "percent",
      "weights": {
        "asha": 5000,
        "ravi": 2500,
        "neha": 2500
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 50000
        },
        {
          "memberId": "ravi",
          "paise": 25000
        },
        {
          "memberId": "neha",
          "paise": 24999
        }
      ]
    },
    {
      "name": "percent 0/100",
      "totalPaise": 4321,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "percent",
      "weights": {
        "asha": 0,
        "ravi": 10000
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 0
        },
        {
          "memberId": "ravi",
          "paise": 4321
        }
      ]
    },
    {
      "name": "percent 12.5/87.5",
      "totalPaise": 77777,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "percent",
      "weights": {
        "asha": 1250,
        "ravi": 8750
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 9723
        },
        {
          "memberId": "ravi",
          "paise": 68054
        }
      ]
    },
    {
      "name": "exact 700/300",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "exact",
      "weights": {
        "asha": 700,
        "ravi": 300
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 700
        },
        {
          "memberId": "ravi",
          "paise": 300
        }
      ]
    },
    {
      "name": "exact with a zero member",
      "totalPaise": 500,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "exact",
      "weights": {
        "asha": 500
      },
      "expected": [
        {
          "memberId": "asha",
          "paise": 500
        },
        {
          "memberId": "ravi",
          "paise": 0
        },
        {
          "memberId": "neha",
          "paise": 0
        }
      ]
    },
    {
      "name": "error: percent does not sum to 100%",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "method": "percent",
      "weights": {
        "asha": 3333,
        "ravi": 3333,
        "neha": 3333
      },
      "expectedError": "PERCENT_SUM"
    },
    {
      "name": "error: exact does not sum to total",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "exact",
      "weights": {
        "asha": 600,
        "ravi": 300
      },
      "expectedError": "EXACT_SUM"
    },
    {
      "name": "error: all shares zero",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "shares",
      "weights": {
        "asha": 0,
        "ravi": 0
      },
      "expectedError": "ZERO_WEIGHTS"
    },
    {
      "name": "error: no members",
      "totalPaise": 1000,
      "members": [],
      "method": "equal",
      "expectedError": "EMPTY_MEMBERS"
    },
    {
      "name": "error: duplicate member",
      "totalPaise": 1000,
      "members": [
        "asha",
        "asha"
      ],
      "method": "equal",
      "expectedError": "DUPLICATE_MEMBER"
    },
    {
      "name": "error: negative weight",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "shares",
      "weights": {
        "asha": -1,
        "ravi": 2
      },
      "expectedError": "NEGATIVE_WEIGHT"
    },
    {
      "name": "error: weight for someone not in the split",
      "totalPaise": 1000,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "shares",
      "weights": {
        "asha": 1,
        "zoya": 1
      },
      "expectedError": "UNKNOWN_MEMBER"
    },
    {
      "name": "error: negative total",
      "totalPaise": -5,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "equal",
      "expectedError": "NEGATIVE_TOTAL"
    },
    {
      "name": "error: total above the cap",
      "totalPaise": 100000000001,
      "members": [
        "asha",
        "ravi"
      ],
      "method": "equal",
      "expectedError": "OVERFLOW"
    }
  ],
  "groups": [
    {
      "name": "dinner and a cab, one settlement",
      "members": [
        "me",
        "asha",
        "ravi",
        "neha"
      ],
      "expenses": [
        {
          "id": "e1",
          "description": "Dinner at Spice Route",
          "totalPaise": 240000,
          "paidBy": {
            "me": 240000
          },
          "members": [
            "me",
            "asha",
            "ravi",
            "neha"
          ],
          "method": "equal"
        },
        {
          "id": "e2",
          "description": "Cab home",
          "totalPaise": 60000,
          "paidBy": {
            "asha": 60000
          },
          "members": [
            "asha",
            "me"
          ],
          "method": "equal"
        }
      ],
      "settlements": [
        {
          "id": "s1",
          "from": "ravi",
          "to": "me",
          "amountPaise": 60000
        }
      ],
      "expectedBalances": {
        "me": 90000,
        "asha": -30000,
        "ravi": 0,
        "neha": -60000
      },
      "expectedTransfers": [
        {
          "from": "neha",
          "to": "me",
          "amountPaise": 60000
        },
        {
          "from": "asha",
          "to": "me",
          "amountPaise": 30000
        }
      ]
    },
    {
      "name": "chain collapses to one transfer",
      "members": [
        "a",
        "b",
        "c"
      ],
      "expenses": [
        {
          "id": "e1",
          "description": "b covers a",
          "totalPaise": 10000,
          "paidBy": {
            "b": 10000
          },
          "members": [
            "a"
          ],
          "method": "equal"
        },
        {
          "id": "e2",
          "description": "c covers b",
          "totalPaise": 10000,
          "paidBy": {
            "c": 10000
          },
          "members": [
            "b"
          ],
          "method": "equal"
        }
      ],
      "settlements": [],
      "expectedBalances": {
        "a": -10000,
        "b": 0,
        "c": 10000
      },
      "expectedTransfers": [
        {
          "from": "a",
          "to": "c",
          "amountPaise": 10000
        }
      ]
    },
    {
      "name": "two payers on one bill",
      "members": [
        "asha",
        "ravi",
        "neha"
      ],
      "expenses": [
        {
          "id": "e1",
          "description": "Groceries",
          "totalPaise": 90001,
          "paidBy": {
            "asha": 50000,
            "ravi": 40001
          },
          "members": [
            "asha",
            "ravi",
            "neha"
          ],
          "method": "equal"
        }
      ],
      "settlements": [],
      "expectedBalances": {
        "asha": 19999,
        "ravi": 10001,
        "neha": -30000
      },
      "expectedTransfers": [
        {
          "from": "neha",
          "to": "asha",
          "amountPaise": 19999
        },
        {
          "from": "neha",
          "to": "ravi",
          "amountPaise": 10001
        }
      ]
    },
    {
      "name": "ties go to group order",
      "members": [
        "p",
        "q",
        "r",
        "s"
      ],
      "expenses": [
        {
          "id": "e1",
          "description": "p pays",
          "totalPaise": 20000,
          "paidBy": {
            "p": 20000
          },
          "members": [
            "p",
            "q",
            "r",
            "s"
          ],
          "method": "equal"
        },
        {
          "id": "e2",
          "description": "q pays",
          "totalPaise": 20000,
          "paidBy": {
            "q": 20000
          },
          "members": [
            "p",
            "q",
            "r",
            "s"
          ],
          "method": "equal"
        }
      ],
      "settlements": [],
      "expectedBalances": {
        "p": 10000,
        "q": 10000,
        "r": -10000,
        "s": -10000
      },
      "expectedTransfers": [
        {
          "from": "r",
          "to": "p",
          "amountPaise": 10000
        },
        {
          "from": "s",
          "to": "q",
          "amountPaise": 10000
        }
      ]
    },
    {
      "name": "trip with shares and percent",
      "members": [
        "me",
        "asha",
        "ravi",
        "neha"
      ],
      "expenses": [
        {
          "id": "e1",
          "description": "Homestay",
          "totalPaise": 1200000,
          "paidBy": {
            "me": 1200000
          },
          "members": [
            "me",
            "asha",
            "ravi",
            "neha"
          ],
          "method": "shares",
          "weights": {
            "me": 2,
            "asha": 2,
            "ravi": 1,
            "neha": 1
          }
        },
        {
          "id": "e2",
          "description": "Fuel",
          "totalPaise": 333333,
          "paidBy": {
            "ravi": 333333
          },
          "members": [
            "me",
            "asha",
            "ravi",
            "neha"
          ],
          "method": "percent",
          "weights": {
            "me": 2500,
            "asha": 2500,
            "ravi": 4000,
            "neha": 1000
          }
        },
        {
          "id": "e3",
          "description": "Snacks",
          "totalPaise": 45678,
          "paidBy": {
            "neha": 45678
          },
          "members": [
            "asha",
            "neha"
          ],
          "method": "exact",
          "weights": {
            "asha": 20000,
            "neha": 25678
          }
        }
      ],
      "settlements": [
        {
          "id": "s1",
          "from": "asha",
          "to": "me",
          "amountPaise": 100000
        }
      ],
      "expectedBalances": {
        "me": 616666,
        "asha": -403333,
        "ravi": 0,
        "neha": -213333
      },
      "expectedTransfers": [
        {
          "from": "asha",
          "to": "me",
          "amountPaise": 403333
        },
        {
          "from": "neha",
          "to": "me",
          "amountPaise": 213333
        }
      ]
    },
    {
      "name": "already settled",
      "members": [
        "a",
        "b"
      ],
      "expenses": [
        {
          "id": "e1",
          "description": "lunch",
          "totalPaise": 50000,
          "paidBy": {
            "a": 50000
          },
          "members": [
            "a",
            "b"
          ],
          "method": "equal"
        }
      ],
      "settlements": [
        {
          "id": "s1",
          "from": "b",
          "to": "a",
          "amountPaise": 25000
        }
      ],
      "expectedBalances": {
        "a": 0,
        "b": 0
      },
      "expectedTransfers": []
    },
    {
      "name": "overpaid settlement flips the debt",
      "members": [
        "a",
        "b"
      ],
      "expenses": [
        {
          "id": "e1",
          "description": "lunch",
          "totalPaise": 50000,
          "paidBy": {
            "a": 50000
          },
          "members": [
            "a",
            "b"
          ],
          "method": "equal"
        }
      ],
      "settlements": [
        {
          "id": "s1",
          "from": "b",
          "to": "a",
          "amountPaise": 30000
        }
      ],
      "expectedBalances": {
        "a": -5000,
        "b": 5000
      },
      "expectedTransfers": [
        {
          "from": "a",
          "to": "b",
          "amountPaise": 5000
        }
      ]
    },
    {
      "name": "five people, many debts",
      "members": [
        "u1",
        "u2",
        "u3",
        "u4",
        "u5"
      ],
      "expenses": [
        {
          "id": "e1",
          "description": "x",
          "totalPaise": 100000,
          "paidBy": {
            "u1": 100000
          },
          "members": [
            "u1",
            "u2",
            "u3",
            "u4",
            "u5"
          ],
          "method": "equal"
        },
        {
          "id": "e2",
          "description": "y",
          "totalPaise": 37001,
          "paidBy": {
            "u2": 37001
          },
          "members": [
            "u3",
            "u4"
          ],
          "method": "equal"
        },
        {
          "id": "e3",
          "description": "z",
          "totalPaise": 12345,
          "paidBy": {
            "u5": 12345
          },
          "members": [
            "u1",
            "u5"
          ],
          "method": "shares",
          "weights": {
            "u1": 1,
            "u5": 4
          }
        },
        {
          "id": "e4",
          "description": "w",
          "totalPaise": 8000,
          "paidBy": {
            "u4": 8000
          },
          "members": [
            "u2"
          ],
          "method": "equal"
        }
      ],
      "settlements": [],
      "expectedBalances": {
        "u1": 77531,
        "u2": 9001,
        "u3": -38501,
        "u4": -30500,
        "u5": -17531
      },
      "expectedTransfers": [
        {
          "from": "u3",
          "to": "u1",
          "amountPaise": 38501
        },
        {
          "from": "u4",
          "to": "u1",
          "amountPaise": 30500
        },
        {
          "from": "u5",
          "to": "u2",
          "amountPaise": 9001
        },
        {
          "from": "u5",
          "to": "u1",
          "amountPaise": 8530
        }
      ]
    }
  ]
}
"""
