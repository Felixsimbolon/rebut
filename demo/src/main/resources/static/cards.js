// The test cards are payment methods of the fake bank. The ids are what the demo service accepts. Shared by the store's
// checkout and Rebut Pay, so the two pages offer the same four. resale says the same about a resale purchase.
export const CARDS = [
  { id: "ok", name: "Approved", text: "The bank approves at once. The order should end CONFIRMED.",
    resale: "The bank approves at once. The purchase should end COMPLETED." },
  { id: "decline", name: "Declined", text: "The bank refuses. No money moves, the tickets go back on sale and the order ends PAYMENT_FAILED.",
    resale: "The bank refuses. No money moves, the listing goes back on sale and the purchase ends PAYMENT_FAILED." },
  { id: "slow", name: "Slow bank", text: "The bank answers after 5 seconds, longer than the 2 seconds Payment waits. Payment then asks the bank what happened, so the order can sit in PAYMENT_CHECKING before it ends.",
    resale: "The bank answers after 5 seconds, longer than the 2 seconds Payment waits. Payment then asks the bank what happened, so the purchase can sit in PAYMENT_CHECKING before it ends." },
  { id: "no_reply", name: "Bank never answers", text: "The bank takes the money and never replies. Payment finds out by asking, so the order waits in PAYMENT_CHECKING. If the hold ran out first, the money is refunded.",
    resale: "The bank takes the money and never replies. Payment finds out by asking. If the reservation ran out first, you get the ticket only if it is still on sale; otherwise the money is refunded." },
];
