package core

import (
	"encoding/json"
	"strconv"
)

// JObj 把任意值转成 map。
func JObj(v interface{}) map[string]interface{} {
	if m, ok := v.(map[string]interface{}); ok {
		return m
	}
	return map[string]interface{}{}
}

// JArr 把任意值转成数组。
func JArr(v interface{}) []interface{} {
	if a, ok := v.([]interface{}); ok {
		return a
	}
	return []interface{}{}
}

// JStr 取字符串字段。
func JStr(m map[string]interface{}, key string) string {
	if m == nil {
		return ""
	}
	if s, ok := m[key].(string); ok {
		return s
	}
	if v := m[key]; v != nil {
		return str(v)
	}
	return ""
}

// JStrDef 取字符串字段，空则用默认值。
func JStrDef(m map[string]interface{}, key, def string) string {
	if v := JStr(m, key); v != "" {
		return v
	}
	return def
}

func str(v interface{}) string {
	switch x := v.(type) {
	case string:
		return x
	case float64:
		if x == float64(int64(x)) {
			return itoa(int64(x))
		}
		return ftoa(x)
	case bool:
		if x {
			return "true"
		}
		return "false"
	case nil:
		return ""
	default:
		b, _ := json.Marshal(x)
		return string(b)
	}
}

func itoa(n int64) string {
	if n == 0 {
		return "0"
	}
	neg := n < 0
	if neg {
		n = -n
	}
	var b [20]byte
	i := len(b)
	for n > 0 {
		i--
		b[i] = byte('0' + n%10)
		n /= 10
	}
	if neg {
		i--
		b[i] = '-'
	}
	return string(b[i:])
}

func ftoa(f float64) string {
	b, _ := json.Marshal(f)
	return string(b)
}

// JNum 取整数字段。
func JNum(m map[string]interface{}, key string, def int) int {
	if m == nil {
		return def
	}
	switch x := m[key].(type) {
	case float64:
		return int(x)
	case int:
		return x
	case json.Number:
		n, _ := x.Int64()
		return int(n)
	case string:
		n, _ := strconv.Atoi(x)
		return n
	}
	return def
}

// JFloat 取浮点字段。
func JFloat(m map[string]interface{}, key string, def float64) float64 {
	if m == nil {
		return def
	}
	switch x := m[key].(type) {
	case float64:
		return x
	case int:
		return float64(x)
	case string:
		f, _ := strconv.ParseFloat(x, 64)
		return f
	}
	return def
}

// JBool 判断真值。
func JBool(v interface{}) bool {
	switch x := v.(type) {
	case bool:
		return x
	case float64:
		return x != 0
	case string:
		return x == "true" || x == "1"
	}
	return false
}

// Parse 解析 JSON 字符串。解析失败时返回 nil（兼容旧行为）。
func Parse(s string) interface{} {
	v, _ := ParseErr(s)
	return v
}

// ParseErr 解析 JSON 字符串并返回错误，供需要严格校验的入口使用。
func ParseErr(s string) (interface{}, error) {
	var v interface{}
	if err := json.Unmarshal([]byte(s), &v); err != nil {
		return nil, err
	}
	return v, nil
}

// M 快速构造 map。
func M(kv ...interface{}) map[string]interface{} {
	m := make(map[string]interface{}, len(kv)/2)
	for i := 0; i+1 < len(kv); i += 2 {
		m[str(kv[i])] = kv[i+1]
	}
	return m
}

// Dump 序列化为 JSON 字符串。
func Dump(v interface{}) string {
	b, _ := json.Marshal(v)
	return string(b)
}
