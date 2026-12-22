package com.game.lottery.service.postback;

import com.game.lottery.service.postback.adapter.InvalidPostbackException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryParamsTest {

    @Test
    void parse_shouldDecodeNamesAndValues_whenEncoded() {
        QueryParams params = QueryParams.parse("a=1&b%5Fx=hello+world&c=%E2%82%AC&d");
        assertThat(params.value("a")).contains("1");
        assertThat(params.value("b_x")).contains("hello world");
        assertThat(params.value("c")).contains("€");
        assertThat(params.count("d")).isEqualTo(1);
        assertThat(params.value("d")).isEmpty();
    }

    @Test
    void parse_shouldSplitOnFirstEquals() {
        assertThat(QueryParams.parse("url=https://x.test/?a=b").value("url")).contains("https://x.test/?a=b");
    }

    @Test
    void value_shouldBeAbsent_whenEmptyOrMacro() {
        QueryParams params = QueryParams.parse("a=&b=[%REF%]&c=[%ACTIVITY:TYPE%]&d=%5B%25X%25%5D&e=[x]");
        assertThat(params.value("a")).isEmpty();
        assertThat(params.value("b")).isEmpty();
        assertThat(params.value("c")).isEmpty();
        assertThat(params.value("d")).isEmpty();
        assertThat(params.value("e")).contains("[x]");
        assertThat(params.value("missing")).isEmpty();
    }

    @Test
    void decode_shouldKeepInvalidEscapesLiterally() {
        assertThat(QueryParams.decode("100%")).isEqualTo("100%");
        assertThat(QueryParams.decode("%zz%4")).isEqualTo("%zz%4");
        assertThat(QueryParams.decode("%41%42")).isEqualTo("AB");
    }

    @Test
    void requireAtMostOnce_shouldThrow_whenParamRepeated() {
        QueryParams params = QueryParams.parse("tx=1&tx=&other=1&other=2");
        assertThatThrownBy(() -> params.requireAtMostOnce(List.of("tx"))).isInstanceOf(InvalidPostbackException.class)
                .hasMessage("duplicate parameter tx");
        params.requireAtMostOnce(List.of("uid"));
        assertThat(params.all("other")).containsExactly("1", "2");
    }

    @Test
    void parse_shouldReturnEmpty_whenNullOrEmpty() {
        assertThat(QueryParams.parse(null).count("a")).isZero();
        assertThat(QueryParams.parse("").count("a")).isZero();
        assertThat(QueryParams.parse("&&").count("")).isZero();
    }

    @Test
    void redact_shouldMaskOnlyNamedParametersIncludingEncodedNames_whenPresent() {
        assertThat(QueryParams.redact("a=1&hash=x=y&h%61sh=z&b", Set.of("hash")))
                .isEqualTo("a=1&hash=***&h%61sh=***&b");
        assertThat(QueryParams.redact("a=1", Set.of())).isEqualTo("a=1");
        assertThat(QueryParams.redact(null, Set.of("hash"))).isNull();
    }
}
