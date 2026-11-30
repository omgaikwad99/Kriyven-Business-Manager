package com.kriyven.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FormulaTest {

    private static BigDecimal eval(String formula, Map<String, BigDecimal> values) {
        return Formula.parse(formula).evaluate(values::get);
    }

    @Test
    void respectsPrecedenceParenthesesAndUnaryMinus() {
        Map<String, BigDecimal> v = Map.of("a", new BigDecimal("10"), "b", new BigDecimal("4"), "c", new BigDecimal("2.5"));
        assertThat(eval("a - b * c", v)).isEqualByComparingTo("0");
        assertThat(eval("(a - b) * c", v)).isEqualByComparingTo("15");
        assertThat(eval("-a + b / 2", v)).isEqualByComparingTo("-8");
        assertThat(Formula.parse("(price - cost) / qty").references()).containsExactly("price", "cost", "qty");
    }

    @Test
    void missingValuesCountAsZeroAndDivisionByZeroIsEmpty() {
        assertThat(eval("a + missing", Map.of("a", BigDecimal.ONE))).isEqualByComparingTo("1");
        assertThat(eval("a / missing", Map.of("a", BigDecimal.ONE))).isNull();
        assertThat(eval("0.1 + 0.2", Map.of())).isEqualByComparingTo("0.3");
    }

    @Test
    void rejectsAnythingThatIsNotArithmetic() {
        for (String bad : new String[]{"a;b", "a == b", "\"text\"", "a +", "(a", "f(x)", "a.b()", "", "1..2"}) {
            assertThatThrownBy(() -> Formula.parse(bad)).as(bad).isInstanceOf(Formula.FormulaException.class);
        }
        assertThatThrownBy(() -> Formula.parse("1+".repeat(200) + "1")).isInstanceOf(Formula.FormulaException.class);
    }
}
