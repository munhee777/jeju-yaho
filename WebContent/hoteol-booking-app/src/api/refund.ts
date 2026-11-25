export interface RefundQuote {
    totalPrice: number;
    refundRate: number;
    refundAmount: number;
    refundable: boolean;
}

export function describeRefund(quote: RefundQuote): string {
    if (!quote.refundable) return '결제 정보가 없어 자동 환불되지 않습니다.';
    return `예상 환불 금액: ${quote.refundAmount.toLocaleString()}원 (결제 금액 ${quote.totalPrice.toLocaleString()}원의 ${quote.refundRate}%)`;
}
