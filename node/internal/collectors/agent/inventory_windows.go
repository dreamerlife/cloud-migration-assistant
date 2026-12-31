//go:build windows

package agent

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"unsafe"

	"golang.org/x/sys/windows"
)

// 复用 Windows 配置解析器的行格式，逐行限制输出，避免在内存里复制整张进程表。
func appendInventoryRow(buf *bytes.Buffer, row any) error {
	data, err := json.Marshal(row)
	if err != nil {
		return err
	}
	if buf.Len()+len(data)+2 > maxCommandOutputBytes {
		return errors.New("agent: native inventory exceeds output limit")
	}
	if buf.Len() > 1 {
		buf.WriteByte(',')
	}
	buf.Write(data)
	return nil
}

func nativeProcesses(ctx context.Context) ([]byte, error) {
	snapshot, err := windows.CreateToolhelp32Snapshot(windows.TH32CS_SNAPPROCESS, 0)
	if err != nil {
		return nil, err
	}
	defer windows.CloseHandle(snapshot)
	var buf bytes.Buffer
	buf.WriteByte('[')
	owners := make(map[string]string)
	var entry windows.ProcessEntry32
	entry.Size = uint32(unsafe.Sizeof(entry))
	for err = windows.Process32First(snapshot, &entry); err == nil; err = windows.Process32Next(snapshot, &entry) {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		row := struct {
			ProcessId               uint32
			Name, CommandLine, User string
		}{ProcessId: entry.ProcessID, Name: windows.UTF16ToString(entry.ExeFile[:])}
		// 受保护或已退出的进程仍保留快照中的 PID 和名称。
		if h, openErr := openProcessForQuery(entry.ProcessID); openErr == nil {
			row.CommandLine, _ = processCommandLineFromHandle(h)
			row.User = processOwner(h, owners)
			_ = windows.CloseHandle(h)
		}
		if writeErr := appendInventoryRow(&buf, row); writeErr != nil {
			return nil, writeErr
		}
	}
	if !errors.Is(err, windows.ERROR_NO_MORE_FILES) {
		return nil, err
	}
	buf.WriteByte(']')
	return buf.Bytes(), nil
}

func processOwner(h windows.Handle, owners map[string]string) string {
	var token windows.Token
	if windows.OpenProcessToken(h, windows.TOKEN_QUERY, &token) != nil {
		return ""
	}
	defer token.Close()
	user, err := token.GetTokenUser()
	if err != nil {
		return ""
	}
	sid := user.User.Sid
	key := sid.String()
	if name, ok := owners[key]; ok {
		return name
	}
	name, domain, _, err := sid.LookupAccount("")
	if err != nil {
		name = ""
	} else if domain != "" {
		name = domain + "\\" + name
	}
	owners[key] = name
	return name
}

func nativeSockets(ctx context.Context, tcp bool) ([]byte, error) {
	query := queryWindowsUDPTable
	if tcp {
		query = queryWindowsTCPTable
	}
	var buf bytes.Buffer
	buf.WriteByte('[')
	for _, family := range []uint32{winAFInet, winAFInet6} {
		rows, err := query(family)
		if err != nil {
			return nil, err
		}
		for _, c := range rows {
			if ctx.Err() != nil {
				return nil, ctx.Err()
			}
			row := struct {
				LocalAddress, RemoteAddress, State string
				LocalPort, RemotePort              uint16
				OwningProcess                      uint32
			}{c.LocalAddr, c.RemoteAddr, c.StateName, c.LocalPort, c.RemotePort, c.PID}
			if err := appendInventoryRow(&buf, row); err != nil {
				return nil, err
			}
		}
	}
	buf.WriteByte(']')
	return buf.Bytes(), nil
}
