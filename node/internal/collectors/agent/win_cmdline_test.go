package agent

import (
	"reflect"
	"testing"
)

func TestSplitWindowsCommandLine(t *testing.T) {
	cases := []struct {
		in   string
		want []string
	}{
		{`"C:\Program Files\nginx\nginx.exe" -c "C:\Program Files\nginx\conf\nginx.conf" --daemon`,
			[]string{`C:\Program Files\nginx\nginx.exe`, `-c`, `C:\Program Files\nginx\conf\nginx.conf`, `--daemon`}},
		{`java -jar "C:\app\my app.jar" -Xmx512m`, []string{"java", "-jar", `C:\app\my app.jar`, "-Xmx512m"}},
		{`app.exe "a\"b"`, []string{"app.exe", `a"b`}},
		{`app.exe a\\\"b`, []string{"app.exe", `a\"b`}},
		{`app.exe ""`, []string{"app.exe", ""}},
		{"app.exe\targ1   arg2", []string{"app.exe", "arg1", "arg2"}},
		{`"C:\dir with space\app.exe"`, []string{`C:\dir with space\app.exe`}},
		{`  leading trailing  `, []string{"leading", "trailing"}},
		{``, nil},
	}
	for _, c := range cases {
		if got := splitWindowsCommandLine(c.in); !reflect.DeepEqual(got, c.want) {
			t.Fatalf("splitWindowsCommandLine(%q) = %#v, want %#v", c.in, got, c.want)
		}
	}
}
